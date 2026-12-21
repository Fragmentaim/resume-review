package cn.byfragments.resume.account;

import cn.byfragments.resume.common.ApiError;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Map;

@Service
class AccountService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final UserMapper users;
    private final Sessions sessions;
    private final MailSender mail;

    AccountService(UserMapper users, Sessions sessions, MailSender mail) {
        this.users = users;
        this.sessions = sessions;
        this.mail = mail;
    }

    void sendCode(String email) throws IOException {
        if (!User.validEmail(email)) throw new ApiError(400, "invalid_email", "请输入有效邮箱");
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        if (users.reserveCode(email, sessions.digest(email, code)) == 0)
            throw new ApiError(429, "code_rate_limited", "验证码发送太频繁，请稍后再试");
        mail.send(email, code);
    }

    @Transactional
    public User login(String email, String code) {
        if (!User.validEmail(email) || !code.matches("[0-9]{6}")) return null;
        // Returning normally commits a failed attempt as well as consuming a valid code.
        if (!Boolean.TRUE.equals(users.consumeCode(email, sessions.digest(email, code)))) return null;
        users.register(email);
        return users.selectOne(new QueryWrapper<User>().eq("email", email).eq("enabled", true));
    }

    User authenticate(String token) {
        String id = sessions.verify(token);
        User user = users.selectOne(new QueryWrapper<User>().apply("id={0}::uuid", id));
        if (user == null || !user.enabled()) throw new ApiError(401, "unauthorized", "登录已失效");
        return user;
    }

    Map<String, ?> search(String email, String status, int page, int size) {
        var query = new QueryWrapper<User>().apply("email ILIKE {0}", "%" + email + "%");
        switch (status) {
            case "enabled" -> query.eq("enabled", true);
            case "disabled" -> query.eq("enabled", false);
        }
        long total = users.selectCount(query);
        query.orderByDesc("created_at", "id").last("LIMIT " + size + " OFFSET " + (page - 1) * size);
        return Map.of("items", users.selectList(query), "total", total);
    }

    void setEnabled(User actor, String id, boolean enabled) {
        if (!enabled && id.equals(actor.id())) throw new ApiError(409, "admin_status", "无法停用当前管理员");
        if (users.setEnabled(id, enabled) == 0) throw ApiError.notFound();
    }
}
