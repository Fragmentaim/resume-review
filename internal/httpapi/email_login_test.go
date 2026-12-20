package httpapi

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/Fragmentaim/resume-review/internal/account"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/testdb"
	"github.com/google/uuid"
)

func TestEmailLogin(t *testing.T) {
	db := testdb.Open(t)
	suffix := uuid.NewString()[:8] + "@example.test"
	adminEmail, guestEmail, expiredEmail := "admin-"+suffix, "guest-"+suffix, "expired-"+suffix
	sent := make(map[string]string)
	accounts := account.New(db, "dedicated-integration-session-key", func(_ context.Context, email, code string) error {
		if email == "fail-"+suffix {
			return errors.New("SMTP offline")
		}
		sent[email] = code
		return nil
	})
	if err := db.Create(&postgres.User{ID: uuid.NewString(), Email: adminEmail, Role: "admin", Enabled: true}).Error; err != nil {
		t.Fatal(err)
	}
	handler := New(accounts, nil, nil, nil, nil, false, t.TempDir())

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

	send("fail-"+suffix, http.StatusBadGateway)
	send("fail-"+suffix, http.StatusTooManyRequests)
	for i := 0; i < 21; i++ {
		send(uuid.NewString()+suffix, http.StatusNoContent)
	}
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
	if adminUser.Email != adminEmail || adminUser.Role != "admin" {
		t.Fatal("verified administrator must receive the admin role")
	}
	request("GET", "/api/admin/users", nil, admin.Result().Cookies()[0], http.StatusOK)
	request("GET", "/api/admin/observations", nil, admin.Result().Cookies()[0], http.StatusServiceUnavailable)
	login(adminEmail, sent[adminEmail], http.StatusUnauthorized)
	if err := db.Model(&adminUser).Update("role", "user").Error; err != nil {
		t.Fatal(err)
	}
	request("GET", "/api/admin/users", nil, admin.Result().Cookies()[0], http.StatusForbidden)

	send(guestEmail, http.StatusNoContent)
	guest := login(guestEmail, sent[guestEmail], http.StatusOK)
	request("GET", "/api/admin/observations", nil, guest.Result().Cookies()[0], http.StatusForbidden)
	request("GET", "/api/admin/observations/x/y", nil, guest.Result().Cookies()[0], http.StatusForbidden)
	request("GET", "/api/admin/users", nil, guest.Result().Cookies()[0], http.StatusForbidden)
	if err := db.Model(&postgres.EmailLoginCode{}).Where("email = ?", guestEmail).
		Update("sent_at", time.Now().Add(-time.Minute)).Error; err != nil {
		t.Fatal(err)
	}
	send(guestEmail, http.StatusNoContent)
	var first, second postgres.User
	if err := json.Unmarshal(guest.Body.Bytes(), &first); err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(login(guestEmail, sent[guestEmail], http.StatusOK).Body.Bytes(), &second); err != nil {
		t.Fatal(err)
	}
	if first.ID != second.ID {
		t.Fatal("a verified email must reuse its user")
	}

	send(expiredEmail, http.StatusNoContent)
	if err := db.Model(&postgres.EmailLoginCode{}).Where("email = ?", expiredEmail).
		Update("expires_at", time.Now().Add(-time.Second)).Error; err != nil {
		t.Fatal(err)
	}
	login(expiredEmail, sent[expiredEmail], http.StatusUnauthorized)
}
