package cn.byfragments.resume.team.sandbox;

import org.apache.catalina.connector.Connector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
public class SandboxHttpConfig implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {
    private final Connector connector = new Connector();

    SandboxHttpConfig(@Value("${TEAM_HTTP_HOST:127.0.0.1}") String host,
                      @Value("${TEAM_HTTP_PORT:0}") int port) {
        connector.setPort(port);
        connector.setProperty("address", host);
        connector.setProperty("connectionTimeout", "1800000");
    }

    @Override
    public void customize(TomcatServletWebServerFactory factory) {
        factory.addAdditionalTomcatConnectors(connector);
    }

    public int port() {
        return connector.getLocalPort();
    }

    @Bean
    @Order(1)
    SecurityFilterChain sandboxSecurity(HttpSecurity http, SandboxClient sandbox) throws Exception {
        return http.securityMatcher(request -> request.getLocalPort() == port())
                .csrf(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> res.setStatus(401)))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/changed", "/runtime/*", "/mcp/*", "/model/**", "/v1/logs")
                        .access((principal, context) -> {
                            var request = context.getRequest();
                            var team = sandbox.session(request.getHeader("Authorization"));
                            request.setAttribute("sandboxTeam", team);
                            return new AuthorizationDecision(team != null);
                        })
                        .anyRequest().denyAll())
                .build();
    }
}
