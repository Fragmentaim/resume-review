package cn.byfragments.resume;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.document.service.DocumentService;
import cn.byfragments.resume.parsing.PageQueue;
import cn.byfragments.resume.render.Renderer;
import cn.byfragments.resume.team.service.TeamService;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

@SpringBootTest
@TestPropertySource(properties = {
    "spring.rabbitmq.listener.simple.auto-startup=false",
    "SESSION_SECRET=01234567890123456789012345678901", "spring.mail.host=127.0.0.1", "spring.mail.port=1",
    "SMTP_EMAIL=local@example.test", "SMTP_PASSWORD=test", "MODEL_API_KEY=test",
    "PADDLEOCR_ACCESS_TOKEN=test", "SLS_ENDPOINT="
})
@EnabledIfEnvironmentVariable(named="TEST_DATABASE_URL",matches=".+")
@AutoConfigureMockMvc
@DirtiesContext
public abstract class SpringIT {
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected DocumentService store;
    @Autowired protected Renderer renderer;
    @Autowired protected TeamService teams;
    @Autowired protected PageQueue queue;
    @Autowired protected Path root;
    @Autowired protected MockMvc mvc;

    @Autowired private SessionRepository<?> sessions;

    protected Cookie cookie(String id) {
        return cookie(sessions, id);
    }

    private static <S extends Session> Cookie cookie(SessionRepository<S> sessions, String id) {
        S session = sessions.createSession();
        var user = new User(UUID.fromString(id), id + "@example.test", "user", true, null);
        var auth = UsernamePasswordAuthenticationToken.authenticated(user, null, List.of());
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, new SecurityContextImpl(auth));
        sessions.save(session);
        return new Cookie("resume_session", Base64.getEncoder().encodeToString(session.getId().getBytes()));
    }

    @DynamicPropertySource
    static void isolate(DynamicPropertyRegistry props) throws IOException {
        var schema = "test_" + UUID.randomUUID().toString().replace("-", "");
        Path directory = Files.createTempDirectory(Path.of("/tmp"),"jp-");
        props.add("spring.datasource.url", () -> System.getenv("TEST_DATABASE_URL"));
        props.add("spring.datasource.username", () -> System.getenv("TEST_DATABASE_USERNAME"));
        props.add("spring.datasource.password", () -> System.getenv("TEST_DATABASE_PASSWORD"));
        props.add("AMQP_URL", () -> System.getenv().getOrDefault("TEST_AMQP_URL","amqp://localhost/"));
        props.add("spring.datasource.hikari.connection-init-sql",
                () -> "CREATE SCHEMA IF NOT EXISTS " + schema + "; SET search_path TO " + schema);
        props.add("DATA_DIR", directory::toString);
        props.add("TEAM_BRIDGE_DIR", () -> directory.resolve("bridge").toString());
    }

    @AfterAll
    static void clean(@Autowired JdbcTemplate jdbc, @Autowired Path root) throws IOException {
        String schema = jdbc.queryForObject("SELECT current_schema()", String.class);
        if (schema == null || !schema.matches("test_[0-9a-f]{32}")) throw new IllegalStateException("测试库未隔离");
        jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
        FileSystemUtils.deleteRecursively(root);
    }
}
