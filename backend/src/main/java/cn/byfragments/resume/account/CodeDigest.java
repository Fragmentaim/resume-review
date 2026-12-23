package cn.byfragments.resume.account;

import static java.nio.charset.StandardCharsets.UTF_8;

import org.apache.commons.codec.binary.Base64;
import org.apache.commons.codec.digest.HmacAlgorithms;
import org.apache.commons.codec.digest.HmacUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class CodeDigest {
    private final byte[] key;

    CodeDigest(@Value("${SESSION_SECRET}") String secret) {
        key = secret.getBytes(UTF_8);
        if (key.length < 32) throw new IllegalArgumentException("SESSION_SECRET 至少需要 32 个字节");
    }

    String digest(String email, String code) {
        var hmac = new HmacUtils(HmacAlgorithms.HMAC_SHA_256, key);
        return Base64.encodeBase64URLSafeString(hmac.hmac("email-code:" + email + ":" + code));
    }
}
