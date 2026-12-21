package cn.byfragments.resume.account;

import java.io.IOException;

interface MailSender {
    void send(String recipient, String code) throws IOException;
}
