package account

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"mime"
	"net"
	"net/smtp"
	"time"
)

func NewSMTPCodeSender(addr, email, password string) (CodeSender, error) {
	host, _, err := net.SplitHostPort(addr)
	email = normalizeEmail(email)
	if err != nil || host == "" || !validEmail(email) || password == "" {
		return nil, errors.New("请配置 SMTP_ADDR、SMTP_EMAIL 和 SMTP_PASSWORD")
	}
	dialer := tls.Dialer{
		NetDialer: &net.Dialer{Timeout: 10 * time.Second},
		Config:    &tls.Config{ServerName: host, MinVersion: tls.VersionTLS12},
	}
	return func(ctx context.Context, recipient, code string) error {
		conn, err := dialer.DialContext(ctx, "tcp", addr)
		if err != nil {
			return err
		}
		defer conn.Close()
		stop := context.AfterFunc(ctx, func() { _ = conn.Close() })
		defer stop()
		if err := conn.SetDeadline(time.Now().Add(15 * time.Second)); err != nil {
			return err
		}
		client, err := smtp.NewClient(conn, host)
		if err != nil {
			return err
		}
		defer client.Close()
		if err := client.Auth(smtp.PlainAuth("", email, password, host)); err != nil {
			return err
		}
		if err := client.Mail(email); err != nil {
			return err
		}
		if err := client.Rcpt(recipient); err != nil {
			return err
		}
		data, err := client.Data()
		if err != nil {
			return err
		}
		message := fmt.Sprintf("From: %s\r\nTo: %s\r\nDate: %s\r\nSubject: %s\r\nMIME-Version: 1.0\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\n你的简评验证码是 %s，5 分钟内有效。\r\n",
			email, recipient, time.Now().Format(time.RFC1123Z), mime.QEncoding.Encode("UTF-8", "简评登录验证码"), code)
		if _, err := data.Write([]byte(message)); err != nil {
			return err
		}
		return data.Close()
	}, nil
}
