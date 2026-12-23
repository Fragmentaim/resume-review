package cn.byfragments.resume.account;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AccountsTest {
    @Test
    void preservesCodeDigests() {
        var codes = new CodeDigest("0123456789abcdef".repeat(2));
        assertEquals("kVdgRd81sIJG7o8GKar1A018a2dn5sHWlVJUNQXTSas", codes.digest("test@example.test", "012345"));
    }

    @Test
    void singleMailboxOnly() {
        assertTrue(SmtpMailSender.validEmail("demo+tag@example.test"));
        assertFalse(SmtpMailSender.validEmail("Demo <demo@example.test>"));
        assertFalse(SmtpMailSender.validEmail("demo@example.test,guest@example.test"));
        assertFalse(SmtpMailSender.validEmail("demo@example.test\r\nBcc: guest@example.test"));
        assertFalse(SmtpMailSender.validEmail("demo"));
    }
}
