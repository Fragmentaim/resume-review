package cn.byfragments.resume.sandbox;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(TeamSettings.class)
public class SandboxApplication {
    public static void main(String[] args) throws Exception {
        try (var context = SpringApplication.run(SandboxApplication.class, args)) {
            context.getBean(History.class).run();
        }
    }
}
