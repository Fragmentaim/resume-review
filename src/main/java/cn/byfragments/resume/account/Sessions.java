package cn.byfragments.resume.account;

import static java.nio.charset.StandardCharsets.UTF_8;

import cn.byfragments.resume.common.ApiError;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@Component
public final class Sessions {
    static final int AGE = 7 * 24 * 60 * 60;
    private static final Pattern TOKEN = Pattern.compile("(([a-f0-9-]{36}):([0-9]{1,18}))\\.([A-Za-z0-9_-]{43})");
    private final SecretKeySpec key;

    Sessions(@Value("${SESSION_SECRET}") String secret) {
        byte[] bytes = secret.getBytes(UTF_8);
        if (bytes.length < 32) throw new IllegalArgumentException("SESSION_SECRET 至少需要 32 个字符");
        key = new SecretKeySpec(bytes, "HmacSHA256");
    }

    public String issue(String userId) {
        String value = userId + ":" + (Instant.now().getEpochSecond() + AGE);
        return value + "." + sign("email-session:" + value);
    }

    String verify(String token) {
        var m = TOKEN.matcher(token);
        if (!m.matches() || Long.parseLong(m.group(3)) <= Instant.now().getEpochSecond()
                || !MessageDigest.isEqual(sign("email-session:" + m.group(1)).getBytes(UTF_8), m.group(4).getBytes(UTF_8))) {
            throw new ApiError(401, "unauthorized", "登录已失效");
        }
        return m.group(2);
    }

    String digest(String email, String code) {
        return sign("email-code:" + email + ":" + code);
    }

    private String sign(String value) {
        try {
            Mac mac = Mac.getInstance(key.getAlgorithm());
            mac.init(key);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(value.getBytes(UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
