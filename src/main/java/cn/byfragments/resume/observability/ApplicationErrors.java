package cn.byfragments.resume.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.UnsynchronizedAppenderBase;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import lombok.RequiredArgsConstructor;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Map;

@Component
@RequiredArgsConstructor
final class ApplicationErrors extends UnsynchronizedAppenderBase<ILoggingEvent> {
    private final Logger logger = (Logger) LoggerFactory.getLogger("cn.byfragments.resume");
    private final Telemetry telemetry;

    @PostConstruct
    void attach() {
        setContext(logger.getLoggerContext());
        start();
        logger.addAppender(this);
    }

    @PreDestroy
    void detach() {
        logger.detachAppender(this);
        stop();
    }

    @Override
    protected void append(ILoggingEvent event) {
        String source = event.getLoggerName();
        if (event.getLevel() != Level.ERROR || source.equals(SlsArchive.class.getName())) return;

        var causes = new ArrayList<String>();
        var frames = new ArrayList<String>();
        for (var cause = event.getThrowableProxy(); cause != null; cause = cause.getCause()) {
            causes.add(cause.getClassName());
            for (var frame : cause.getStackTraceElementProxyArray()) {
                var location = frame.getStackTraceElement();
                if (location.getClassName().startsWith("cn.byfragments.resume.")) frames.add(location.toString());
            }
        }
        telemetry.applicationError(source, event.getMessage().replace(" {}", ""),
                Map.of("异常类型", causes, "调用位置", frames));
    }
}
