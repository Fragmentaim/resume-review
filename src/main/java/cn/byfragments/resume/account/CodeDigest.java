package cn.byfragments.resume.account;

import static java.nio.charset.StandardCharsets.UTF_8;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.GeneralSecurityException;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@Component
final class CodeDigest {
    private final SecretKeySpec key;

    CodeDigest(@Value("${SESSION_SECRET}") String secret) {
        byte[] bytes = secret.getBytes(UTF_8);
        if (bytes.length < 32) throw new IllegalArgumentException("SESSION_SECRET 至少需要 32 个字符");
        key = new SecretKeySpec(bytes, "HmacSHA256");
    }

    String digest(String email, String code) {
        String value = "email-code:" + email + ":" + code;
        try {
            Mac mac = Mac.getInstance(key.getAlgorithm());
            mac.init(key);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(value.getBytes(UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
