package cn.byfragments.resume.account;

import cn.byfragments.resume.common.ApiError;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.stereotype.Component;

@Component
record LoginSession(AccountService accounts) {
    User login(String email, String code, HttpServletRequest request) {
        var user = accounts.login(email, code);
        if (user == null) throw new ApiError(401, "invalid_code", "验证码错误或已失效，请重新获取");
        var previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        request.getSession().setAttribute("userId", user.id().toString());
        return user;
    }
}
