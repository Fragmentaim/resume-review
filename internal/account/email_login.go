package account

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"errors"
	"fmt"
	"math/big"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/google/uuid"
	"gorm.io/gorm"
	"gorm.io/gorm/clause"
)

const (
	codeLifetime     = 5 * time.Minute
	codeSendInterval = time.Minute
	codeAttemptLimit = 5
)

var (
	ErrSendFailed      = errors.New("验证码邮件发送失败，请 60 秒后重试")
	ErrInvalidEmail    = errors.New("请输入有效邮箱")
	ErrInvalidCode     = errors.New("验证码错误或已失效，请重新获取")
	ErrCodeRateLimited = errors.New("验证码发送太频繁，请稍后再试")
)

type CodeSender func(ctx context.Context, email, code string) error

func (s *Service) SendEmailCode(ctx context.Context, email string) error {
	email = normalizeEmail(email)
	if !validEmail(email) {
		return ErrInvalidEmail
	}
	number, err := rand.Int(rand.Reader, big.NewInt(1_000_000))
	if err != nil {
		return err
	}
	code := fmt.Sprintf("%06d", number.Int64())
	now := time.Now()
	record := postgres.EmailLoginCode{
		Email: email, Digest: s.emailCodeDigest(email, code), SentAt: now, ExpiresAt: now.Add(codeLifetime),
	}
	result := s.db.WithContext(ctx).Clauses(clause.OnConflict{
		Columns:   []clause.Column{{Name: "email"}},
		DoUpdates: clause.AssignmentColumns([]string{"digest", "sent_at", "expires_at", "attempts"}),
		Where: clause.Where{Exprs: []clause.Expression{
			clause.Lte{Column: clause.Column{Table: "email_login_codes", Name: "sent_at"}, Value: now.Add(-codeSendInterval)},
		}},
	}).Create(&record)
	if result.Error != nil {
		return result.Error
	}
	if result.RowsAffected == 0 {
		return ErrCodeRateLimited
	}
	if err := s.sendCode(ctx, email, code); err != nil {
		return fmt.Errorf("%w: %w", ErrSendFailed, err)
	}
	return nil
}

func (s *Service) LoginWithEmailCode(ctx context.Context, email, code string) (postgres.User, error) {
	email = normalizeEmail(email)
	code = strings.TrimSpace(code)
	var user postgres.User
	if !validEmail(email) || len(code) != 6 || strings.Trim(code, "0123456789") != "" {
		return user, ErrInvalidCode
	}
	role := s.role(email)
	verified := false
	err := s.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		var record postgres.EmailLoginCode
		err := tx.Clauses(clause.Locking{Strength: "UPDATE"}).Take(&record, "email = ?", email).Error
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return ErrInvalidCode
		}
		if err != nil {
			return err
		}
		if !time.Now().Before(record.ExpiresAt) || record.Attempts >= codeAttemptLimit {
			return ErrInvalidCode
		}
		if !hmac.Equal([]byte(record.Digest), []byte(s.emailCodeDigest(email, code))) {
			return tx.Model(&record).Update("attempts", record.Attempts+1).Error
		}
		if err := tx.Model(&record).Update("attempts", codeAttemptLimit).Error; err != nil {
			return err
		}
		if err := tx.Where(&postgres.User{Email: email}).
			Attrs(postgres.User{ID: uuid.NewString(), Role: role, Enabled: true}).FirstOrCreate(&user).Error; err != nil {
			return err
		}
		verified = user.Enabled
		return nil
	})
	if err != nil {
		return postgres.User{}, err
	}
	if !verified {
		return postgres.User{}, ErrInvalidCode
	}
	user.Role = role
	return user, nil
}

func (s *Service) emailCodeDigest(email, code string) string {
	return s.sign("email-code:" + email + ":" + code)
}
