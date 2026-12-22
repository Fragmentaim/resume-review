package cn.byfragments.resume.observability;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

class ApplicationErrorsTest {
    @Test
    void archivesErrorLocationWithoutMailContentsOrRecursiveSlsErrors() {
        var telemetry = mock(Telemetry.class);
        var appender = new ApplicationErrors(telemetry);
        var logger = LoggerFactory.getLogger(getClass());
        appender.attach();
        try {
            logger.warn("验证码无效");
            LoggerFactory.getLogger(SlsArchive.class).error("SLS 写入失败");
            logger.error("验证码邮件发送失败", new IllegalArgumentException("private@example.test"));
            var detail = ArgumentCaptor.forClass(Object.class);
            verify(telemetry).applicationError(eq(getClass().getName()), eq("验证码邮件发送失败"), detail.capture());
            assertTrue(detail.getValue().toString().contains("ApplicationErrorsTest.java"));
            assertFalse(detail.getValue().toString().contains("private@example.test"));
            verifyNoMoreInteractions(telemetry);
        } finally {
            appender.detach();
        }
    }
}
