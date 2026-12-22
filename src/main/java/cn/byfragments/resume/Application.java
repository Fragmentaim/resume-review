package cn.byfragments.resume;

import cn.byfragments.resume.observability.Telemetry;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Application {
    public static void main(String[] args) {
        Telemetry.setup();
        SpringApplication.run(Application.class, args);
    }
}
