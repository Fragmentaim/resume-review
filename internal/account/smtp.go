package account

import (
	"context"
	"crypto/tls"
	"encoding/base64"
	"errors"
	"fmt"
	"mime"
	"net"
	"net/smtp"
	"strings"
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
		message := loginMail(email, recipient, code)
		if _, err := data.Write([]byte(message)); err != nil {
			return err
		}
		return data.Close()
	}, nil
}

func loginMail(from, to, code string) string {
	const card = `<!doctype html><html lang="zh-CN"><body style="margin:0;background:#f3f5f8;color:#1b2333;font-family:Arial,'PingFang SC',sans-serif">
<table role="presentation" width="100%%" cellpadding="0" cellspacing="0"><tr><td align="center" style="padding:36px 12px">
<table role="presentation" width="100%%" cellpadding="0" cellspacing="0" style="max-width:460px;background:white;border:1px solid #e4e8ef;border-radius:18px">
<tr><td style="padding:28px 30px 18px;font-weight:bold;font-size:19px"><span style="color:#3560d8">◩</span> 简评</td></tr>
<tr><td style="padding:0 30px 20px"><h1 style="font-size:23px;margin:12px 0">登录验证码</h1>
<p style="font-size:14px;color:#535f73">请在简评登录页输入以下 6 位数字，%d 分钟内有效。</p>
<div style="background:#eff4ff;border-radius:12px;padding:20px 0;text-align:center;font:bold 34px monospace;letter-spacing:6px;color:#234ec1">%s</div></td></tr>
<tr><td style="padding:0 30px 26px;color:#717b8d;font-size:13px;line-height:1.8">请勿将验证码转发给他人。若非本人操作，忽略此邮件即可。</td></tr>
</table></td></tr></table></body></html>`
	body := base64.StdEncoding.EncodeToString([]byte(fmt.Sprintf(card, int(codeLifetime/time.Minute), code)))
	var message strings.Builder
	fmt.Fprintf(&message, "From: %s <%s>\r\nTo: %s\r\nDate: %s\r\nSubject: %s\r\nMIME-Version: 1.0\r\nContent-Type: text/html; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n", mime.QEncoding.Encode("UTF-8", "简评"), from, to, time.Now().Format(time.RFC1123Z), mime.QEncoding.Encode("UTF-8", "简评登录验证码"))
	for len(body) > 76 {
		message.WriteString(body[:76])
		message.WriteString("\r\n")
		body = body[76:]
	}
	message.WriteString(body)
	message.WriteString("\r\n")
	return message.String()
}
