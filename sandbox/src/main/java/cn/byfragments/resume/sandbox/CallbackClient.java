package cn.byfragments.resume.sandbox;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
final class CallbackClient {
    private static final Logger log = LoggerFactory.getLogger(CallbackClient.class);
    private final RestClient client;

    CallbackClient(TeamSettings settings) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1000);
        factory.setReadTimeout(3000);
        client = RestClient.builder().baseUrl(settings.gateway()).requestFactory(factory)
                .defaultHeaders(h -> h.setBearerAuth(settings.token().toString())).build();
    }

    void changed() {
        post("/changed", null);
    }

    void report(String role, ObjectNode event) {
        post("/runtime/" + role, event);
    }

    private void post(String path, ObjectNode payload) {
        try {
            var request = client.post().uri(path);
            if (payload != null) request.contentType(MediaType.APPLICATION_JSON).body(payload.toString());
            request.retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            log.error("上报失败 {}", path, e);
        }
    }
}
