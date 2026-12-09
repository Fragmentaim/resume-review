package httpapi

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/Fragmentaim/resume-review/internal/account"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/google/uuid"
)

func TestEmailLogin(t *testing.T) {
	dsn := os.Getenv("TEST_DATABASE_URL")
	if dsn == "" {
		t.Skip("set TEST_DATABASE_URL to run PostgreSQL auth tests")
	}
	db, err := postgres.Open(dsn)
	if err != nil {
		t.Fatal(err)
	}
	pool, err := db.DB()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = pool.Close() })

	ctx := context.Background()
	suffix := uuid.NewString()[:8] + "@example.test"
	adminEmail, guestEmail, expiredEmail, legacyEmail := "admin-"+suffix, "guest-"+suffix, "expired-"+suffix, "legacy-"+suffix
	accounts := account.New(db, "dedicated-integration-session-key")
	existing, err := accounts.Register(ctx, adminEmail, "legacy-password")
	if err != nil {
		t.Fatal(err)
	}
	if err := accounts.SeedAdmin(ctx, legacyEmail, "legacy-password"); err != nil {
		t.Fatal(err)
	}
	legacy, err := accounts.Login(ctx, legacyEmail, "legacy-password")
	if err != nil {
		t.Fatal(err)
	}
	oldCookie := &http.Cookie{Name: "resume_session", Value: accounts.Token(legacy)}
	sent := make(map[string]string)
	if err := accounts.EnableEmailLogin(adminEmail, func(_ context.Context, email, code string) error {
		sent[email] = code
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	handler := New(accounts, nil, nil, nil, db, false, t.TempDir())

	request := func(method, path string, body map[string]string, cookie *http.Cookie, status int) *httptest.ResponseRecorder {
		t.Helper()
		payload, err := json.Marshal(body)
		if err != nil {
			t.Fatal(err)
		}
		req := httptest.NewRequest(method, path, bytes.NewReader(payload))
		if cookie != nil {
			req.AddCookie(cookie)
		}
		response := httptest.NewRecorder()
		handler.ServeHTTP(response, req)
		if response.Code != status {
			t.Fatalf("%s %s: got %d, want %d (%s)", method, path, response.Code, status, response.Body)
		}
		return response
	}
	send := func(email string, status int) {
		t.Helper()
		request("POST", "/api/auth/code", map[string]string{"email": email}, nil, status)
	}
	login := func(email, code string, status int) *httptest.ResponseRecorder {
		t.Helper()
		return request("POST", "/api/auth/login", map[string]string{"email": email, "code": code}, nil, status)
	}

	request("GET", "/api/admin/users", nil, oldCookie, http.StatusUnauthorized)
	request("POST", "/api/auth/register", map[string]string{"email": adminEmail, "password": "legacy-password"}, nil, http.StatusMethodNotAllowed)
	request("POST", "/api/auth/login", map[string]string{"email": legacyEmail, "password": "legacy-password"}, nil, http.StatusUnauthorized)

	send(strings.ToUpper(adminEmail), http.StatusNoContent)
	send(adminEmail, http.StatusTooManyRequests)
	code := sent[adminEmail]
	if len(code) != 6 {
		t.Fatal("sender did not receive a six-digit code for the normalized email")
	}
	bad := "000000"
	if bad == code {
		bad = "999999"
	}
	for range 5 {
		login(adminEmail, bad, http.StatusUnauthorized)
	}
	login(adminEmail, code, http.StatusUnauthorized)
	if err := db.Model(&postgres.EmailLoginCode{}).Where("email = ?", adminEmail).
		Update("sent_at", time.Now().Add(-time.Minute)).Error; err != nil {
		t.Fatal(err)
	}
	send(adminEmail, http.StatusNoContent)
	admin := login(adminEmail, sent[adminEmail], http.StatusOK)
	var adminUser postgres.User
	if err := json.Unmarshal(admin.Body.Bytes(), &adminUser); err != nil {
		t.Fatal(err)
	}
	if adminUser.ID != existing.ID || adminUser.Role != "admin" {
		t.Fatal("verified administrator must reuse the existing account and receive the admin role")
	}
	request("GET", "/api/admin/users", nil, admin.Result().Cookies()[0], http.StatusOK)
	login(adminEmail, sent[adminEmail], http.StatusUnauthorized)

	send(guestEmail, http.StatusNoContent)
	guest := login(guestEmail, sent[guestEmail], http.StatusOK)
	request("GET", "/api/admin/users", nil, guest.Result().Cookies()[0], http.StatusForbidden)
	send(legacyEmail, http.StatusNoContent)
	formerAdmin := login(legacyEmail, sent[legacyEmail], http.StatusOK)
	request("GET", "/api/admin/users", nil, formerAdmin.Result().Cookies()[0], http.StatusForbidden)
	send(expiredEmail, http.StatusNoContent)
	if err := db.Model(&postgres.EmailLoginCode{}).Where("email = ?", expiredEmail).
		Update("expires_at", time.Now().Add(-time.Second)).Error; err != nil {
		t.Fatal(err)
	}
	login(expiredEmail, sent[expiredEmail], http.StatusUnauthorized)
}
