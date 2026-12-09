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
	"github.com/google/uuid"
	"golang.org/x/crypto/bcrypt"
	"gorm.io/gorm"
)

var (
	ErrCredentials         = errors.New("邮箱或密码错误")
	ErrInvalidRegistration = errors.New("请输入有效邮箱和 8–72 字节的密码")
	ErrDuplicateEmail      = errors.New("该邮箱已注册")
	ErrLastAdmin           = errors.New("无法停用当前管理员")
)

type Service struct {
	db     *gorm.DB
	secret []byte
	email  *emailLogin
}

const SessionAge = 7 * 24 * time.Hour

func New(db *gorm.DB, secret string) *Service {
	return &Service{db: db, secret: []byte(secret)}
}

func normalizeEmail(email string) string { return strings.ToLower(strings.TrimSpace(email)) }

func (s *Service) Register(ctx context.Context, email, password string) (postgres.User, error) {
	return s.create(ctx, email, password, "user")
}

func (s *Service) create(ctx context.Context, email, password, role string) (postgres.User, error) {
	email = normalizeEmail(email)
	if !validEmail(email) || len(password) < 8 || len(password) > 72 {
		return postgres.User{}, ErrInvalidRegistration
	}
	hash, err := bcrypt.GenerateFromPassword([]byte(password), bcrypt.DefaultCost)
	if err != nil {
		return postgres.User{}, err
	}
	user := postgres.User{ID: uuid.NewString(), Email: email, PasswordHash: string(hash), Role: role, Enabled: true}
	err = s.db.WithContext(ctx).Create(&user).Error
	if errors.Is(err, gorm.ErrDuplicatedKey) {
		return postgres.User{}, ErrDuplicateEmail
	}
	return user, err
}

func validEmail(email string) bool {
	address, err := mail.ParseAddress(email)
	return err == nil && address.Address == email && len(email) <= 254
}

func (s *Service) SeedAdmin(ctx context.Context, email, password string) error {
	if email == "" && password == "" {
		return nil
	}
	var existing postgres.User
	err := s.db.WithContext(ctx).Where("email = ?", normalizeEmail(email)).Take(&existing).Error
	if err == nil {
		if existing.Role != "admin" {
			return errors.New("预设管理员邮箱已被普通账号使用")
		}
		return nil
	}
	if !errors.Is(err, gorm.ErrRecordNotFound) {
		return err
	}
	_, err = s.create(ctx, email, password, "admin")
	return err
}

func (s *Service) Login(ctx context.Context, email, password string) (postgres.User, error) {
	var user postgres.User
	err := s.db.WithContext(ctx).Where("email = ?", normalizeEmail(email)).Take(&user).Error
	if errors.Is(err, gorm.ErrRecordNotFound) {
		return user, ErrCredentials
	}
	if err != nil {
		return user, err
	}
	if !user.Enabled || bcrypt.CompareHashAndPassword([]byte(user.PasswordHash), []byte(password)) != nil {
		return user, ErrCredentials
	}
	return user, nil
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
	s.applyEmailRole(&user)
	return user, err
}

func (s *Service) Token(user postgres.User) string {
	value := fmt.Sprintf("%s:%d", user.ID, time.Now().Add(SessionAge).Unix())
	return value + "." + s.sessionSign(value)
}

func (s *Service) sessionSign(value string) string {
	if s.EmailLoginEnabled() {
		// Password sessions must prove mailbox ownership before they can gain an email role.
		value = "email-session:" + value
	}
	return s.sign(value)
}

func (s *Service) applyEmailRole(user *postgres.User) {
	if s.EmailLoginEnabled() {
		user.Role = "user"
		if user.Email == s.email.admin {
			user.Role = "admin"
		}
	}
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
		s.applyEmailRole(&users[i])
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
