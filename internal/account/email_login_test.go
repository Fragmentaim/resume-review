package account

import (
	"context"
	"errors"
	"testing"

	"github.com/Fragmentaim/resume-review/internal/testdb"
)

func TestConcurrentCodeUse(t *testing.T) {
	const requests = 12
	const email = "user@example.test"
	sent := make(chan string, requests)
	service, err := New(testdb.Open(t), "test-secret", "admin@example.test", func(_ context.Context, _ string, code string) error {
		sent <- code
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	checkOneSuccess := func(action func() error, rejected error) {
		t.Helper()
		start := make(chan struct{})
		results := make(chan error, requests)
		for range requests {
			go func() { <-start; results <- action() }()
		}
		close(start)
		successes := 0
		for range requests {
			err := <-results
			if err == nil {
				successes++
			} else if !errors.Is(err, rejected) {
				t.Error(err)
			}
		}
		if successes != 1 {
			t.Fatalf("got %d successes for %d simultaneous requests", successes, requests)
		}
	}
	checkOneSuccess(func() error { return service.SendEmailCode(t.Context(), email) }, ErrCodeRateLimited)
	if len(sent) != 1 {
		t.Fatalf("sent %d codes", len(sent))
	}
	code := <-sent
	checkOneSuccess(func() error {
		_, err := service.LoginWithEmailCode(t.Context(), email, code)
		return err
	}, ErrInvalidCode)
}
