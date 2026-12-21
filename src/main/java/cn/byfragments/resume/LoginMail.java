package cn.byfragments.resume;

import static java.nio.charset.StandardCharsets.UTF_8;

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.util.Locale;
import java.util.Properties;

final class LoginMail {
    private final Session session;
    private final String sender;
    private final String password;

    LoginMail(String address, String sender, String password) {
        URI smtp = URI.create("smtps://" + address);
        this.sender = sender.strip().toLowerCase(Locale.ROOT);
        this.password = password;
        if (smtp.getHost() == null || smtp.getPort() < 1 || !valid(this.sender) || password.isEmpty()) {
            throw new IllegalArgumentException("请配置 SMTP_ADDR、SMTP_EMAIL 和 SMTP_PASSWORD");
        }
        Properties config = new Properties();
        config.setProperty("mail.smtp.host", smtp.getHost());
        config.setProperty("mail.smtp.port", String.valueOf(smtp.getPort()));
        config.setProperty("mail.smtp.ssl.enable", "true");
        config.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        config.setProperty("mail.smtp.auth", "true");
        config.setProperty("mail.smtp.auth.mechanisms", "PLAIN");
        config.setProperty("mail.smtp.connectiontimeout", "10000");
        config.setProperty("mail.smtp.timeout", "15000");
        config.setProperty("mail.smtp.writetimeout", "15000");
        session = Session.getInstance(config);
    }

    static boolean valid(String email) {
        if (email.getBytes(UTF_8).length > 254 || email.indexOf('@') < 1 || email.contains("\n") || email.contains("\r")) return false;
        try {
            var address = new InternetAddress(email, true);
            return !address.isGroup() && address.getAddress().equals(email);
        } catch (AddressException e) {
            return false;
        }
    }

    void send(String recipient, String code) throws MessagingException, UnsupportedEncodingException {
        var message = new MimeMessage(session);
        message.setFrom(new InternetAddress(sender, "简评", "UTF-8"));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient));
        message.setSubject("简评登录验证码", "UTF-8");
        message.setText(CARD.formatted(code), "UTF-8", "html");
        message.setHeader("Content-Transfer-Encoding", "base64");
        Transport.send(message, sender, password);
    }

    private static final String CARD = """
        <!doctype html><html lang="zh-CN"><body style="margin:0;background:#f3f5f8;color:#1b2333;font-family:Arial,'PingFang SC',sans-serif">
        <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"><tr><td align="center" style="padding:36px 12px">
        <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" style="max-width:460px;background:white;border:1px solid #e4e8ef;border-radius:18px">
        <tr><td style="padding:28px 30px 18px;font-weight:bold;font-size:19px"><span style="color:#3560d8">◩</span> 简评</td></tr>
        <tr><td style="padding:0 30px 20px"><h1 style="font-size:23px;margin:12px 0">登录验证码</h1>
        <p style="font-size:14px;color:#535f73">请在简评登录页输入以下 6 位数字，5 分钟内有效。</p>
        <div style="background:#eff4ff;border-radius:12px;padding:20px 0;text-align:center;font:bold 34px monospace;letter-spacing:6px;color:#234ec1">%s</div></td></tr>
        <tr><td style="padding:0 30px 26px;color:#717b8d;font-size:13px;line-height:1.8">请勿将验证码转发给他人。若非本人操作，忽略此邮件即可。</td></tr>
        </table></td></tr></table></body></html>
        """;
}
