package account

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"fmt"
	"net/mail"
	"strconv"
	"strings"
	"time"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"gorm.io/gorm"
)

var (
	ErrCredentials = errors.New("登录已失效")
	ErrLastAdmin   = errors.New("无法停用当前管理员")
)

type Service struct {
	db       *gorm.DB
	secret   []byte
	admin    string
	sendCode CodeSender
}

const SessionAge = 7 * 24 * time.Hour

func New(db *gorm.DB, secret, admin string, sender CodeSender) (*Service, error) {
	admin = normalizeEmail(admin)
	if !validEmail(admin) {
		return nil, errors.New("EMAIL_ADMIN_EMAIL 必须是有效邮箱")
	}
	return &Service{db: db, secret: []byte(secret), admin: admin, sendCode: sender}, nil
}

func normalizeEmail(email string) string { return strings.ToLower(strings.TrimSpace(email)) }

func validEmail(email string) bool {
	address, err := mail.ParseAddress(email)
	return err == nil && address.Address == email && len(email) <= 254
}

func (s *Service) User(ctx context.Context, token string) (postgres.User, error) {
	var user postgres.User
	value, signature, ok := strings.Cut(token, ".")
	if !ok || !hmac.Equal([]byte(signature), []byte(s.sessionSign(value))) {
		return user, ErrCredentials
	}
	id, expiry, ok := strings.Cut(value, ":")
	deadline, err := strconv.ParseInt(expiry, 10, 64)
	if !ok || err != nil || time.Now().Unix() >= deadline {
		return user, ErrCredentials
	}
	err = s.db.WithContext(ctx).Where("id = ? AND enabled = ?", id, true).Take(&user).Error
	if errors.Is(err, gorm.ErrRecordNotFound) {
		return user, ErrCredentials
	}
	user.Role = s.role(user.Email)
	return user, err
}

func (s *Service) Token(user postgres.User) string {
	value := fmt.Sprintf("%s:%d", user.ID, time.Now().Add(SessionAge).Unix())
	return value + "." + s.sessionSign(value)
}

func (s *Service) sessionSign(value string) string {
	return s.sign("email-session:" + value)
}

func (s *Service) role(email string) string {
	if email == s.admin {
		return "admin"
	}
	return "user"
}

func (s *Service) sign(value string) string {
	hash := hmac.New(sha256.New, s.secret)
	hash.Write([]byte(value))
	return base64.RawURLEncoding.EncodeToString(hash.Sum(nil))
}

func (s *Service) List(ctx context.Context, query, status string, offset, limit int) ([]postgres.User, int64, error) {
	users := []postgres.User{}
	db := s.db.WithContext(ctx).Model(&postgres.User{})
	if query != "" {
		db = db.Where("email ILIKE ?", "%"+query+"%")
	}
	switch status {
	case "enabled":
		db = db.Where("enabled = ?", true)
	case "disabled":
		db = db.Where("enabled = ?", false)
	}
	var count int64
	if err := db.Count(&count).Error; err != nil {
		return nil, 0, err
	}
	err := db.Order("created_at DESC, id DESC").Offset(offset).Limit(limit).Find(&users).Error
	for i := range users {
		users[i].Role = s.role(users[i].Email)
	}
	return users, count, err
}

func (s *Service) SetEnabled(ctx context.Context, actor, id string, enabled bool) error {
	if actor == id && !enabled {
		return ErrLastAdmin
	}
	result := s.db.WithContext(ctx).Model(&postgres.User{}).Where("id = ?", id).Update("enabled", enabled)
	if result.Error != nil {
		return result.Error
	}
	if result.RowsAffected == 0 {
		return gorm.ErrRecordNotFound
	}
	return nil
}
