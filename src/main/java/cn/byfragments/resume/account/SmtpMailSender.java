package cn.byfragments.resume.account;

import static java.nio.charset.StandardCharsets.UTF_8;

import org.springframework.boot.autoconfigure.mail.MailProperties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Locale;

@Component
final class SmtpMailSender implements MailSender {
    private final JavaMailSender mail;
    private final String from;
    private final String template;

    SmtpMailSender(JavaMailSender mail, MailProperties config) throws IOException {
        this.mail = mail;
        from = config.getUsername().strip().toLowerCase(Locale.ROOT);
        if (!User.validEmail(from) || config.getPassword().isBlank())
            throw new IllegalArgumentException("请配置 SMTP_EMAIL 和 SMTP_PASSWORD");
        template = new ClassPathResource("mail/login-code.html").getContentAsString(UTF_8);
    }

    @Override
    public void send(String recipient, String code) {
        mail.send(message -> {
            var helper = new MimeMessageHelper(message, UTF_8.name());
            helper.setFrom(from, "简评");
            helper.setTo(recipient);
            helper.setSubject("简评登录验证码");
            helper.setText(template.replace("{{code}}", code), true);
            message.setHeader("Content-Transfer-Encoding", "base64");
        });
    }
}
