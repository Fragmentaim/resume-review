package cn.byfragments.resume.account;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.baomidou.mybatisplus.annotation.TableName;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

import java.time.Instant;

@TableName("users")
public record User(String id, String email, String role, boolean enabled, Instant createdAt) {
    static boolean validEmail(String email) {
        if (email.getBytes(UTF_8).length > 254 || email.indexOf('@') < 1 || email.contains("\n") || email.contains("\r")) return false;
        try {
            var address = new InternetAddress(email, true);
            return !address.isGroup() && address.getAddress().equals(email);
        } catch (AddressException e) {
            return false;
        }
    }
}
