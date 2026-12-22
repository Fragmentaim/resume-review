package cn.byfragments.resume.account;

import cn.byfragments.resume.common.ApiError;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class AccountService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final UserMapper users;
    private final EmailLoginCodeMapper loginCodes;
    private final CodeDigest codeDigest;
    private final MailSender mail;

    void sendCode(String email) {
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        if (loginCodes.reserveCode(email, codeDigest.digest(email, code)) == 0)
            throw new ApiError(429, "code_rate_limited", "验证码发送太频繁，请稍后再试");
        mail.send(email, code);
    }

    @Transactional
    public User login(String email, String code) {
        // Returning normally commits a failed attempt as well as consuming a valid code.
        if (!Boolean.TRUE.equals(loginCodes.consumeCode(email, codeDigest.digest(email, code)))) return null;
        users.register(email);
        return users.selectOne(new QueryWrapper<User>().eq("email", email).eq("enabled", true));
    }

    User activeUser(String id) {
        return users.selectOne(new QueryWrapper<User>().apply("id={0}::uuid", id).eq("enabled", true));
    }

    UserPage search(String email, String status, int page, int size) {
        var query = new QueryWrapper<User>().apply(!email.isBlank(), "email ILIKE {0}", "%" + email + "%");
        switch (status) {
            case "enabled" -> query.eq("enabled", true);
            case "disabled" -> query.eq("enabled", false);
        }
        query.orderByDesc("created_at", "id");
        var result = users.selectPage(new Page<User>(page, size), query);
        return new UserPage(result.getRecords(), result.getTotal());
    }

    void setEnabled(User actor, UUID id, boolean enabled) {
        if (!enabled && id.toString().equals(actor.id())) throw new ApiError(409, "admin_status", "无法停用当前管理员");
        var update = new UpdateWrapper<User>().eq("id", id).set("enabled", enabled);
        if (users.update(update) == 0) throw ApiError.notFound();
    }
}
