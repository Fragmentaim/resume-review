package cn.byfragments.resume.account;

import static org.junit.jupiter.api.Assertions.*;

import cn.byfragments.resume.common.ApiError;

import org.junit.jupiter.api.Test;

import java.util.UUID;

class AccountsTest {
    @Test
    void preservesExistingCodeDigestsAndSessionCookies() {
        var sessions = new Sessions("0123456789abcdef".repeat(2));
        assertEquals("kVdgRd81sIJG7o8GKar1A018a2dn5sHWlVJUNQXTSas", sessions.digest("test@example.test", "012345"));
        String id = "de305d54-75b4-431b-adb2-eb6b9e546014";
        String cookie = id + ":4102444800.zcE-mk40NR4sT9nbDA3fr9xrSouX4u27A2li-Mb7agg";
        assertEquals(id, sessions.verify(cookie));
        assertEquals(id, sessions.verify(sessions.issue(id)));
        assertThrows(ApiError.class, () -> sessions.verify(cookie.replace(id, UUID.randomUUID().toString())));
        assertThrows(ApiError.class, () -> sessions.verify(cookie + "x"));
    }

    @Test
    void singleMailboxOnly() {
        assertTrue(User.validEmail("demo+tag@example.test"));
        assertFalse(User.validEmail("Demo <demo@example.test>"));
        assertFalse(User.validEmail("demo@example.test,guest@example.test"));
        assertFalse(User.validEmail("demo@example.test\r\nBcc: guest@example.test"));
        assertFalse(User.validEmail("demo"));
    }
}
