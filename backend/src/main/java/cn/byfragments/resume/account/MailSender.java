package cn.byfragments.resume.account;

interface MailSender {
    void send(String recipient, String code);
}
