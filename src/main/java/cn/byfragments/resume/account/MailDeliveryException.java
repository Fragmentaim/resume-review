package cn.byfragments.resume.account;

public final class MailDeliveryException extends RuntimeException {
    MailDeliveryException(Exception cause) {
        super("验证码邮件发送失败", cause);
    }
}
