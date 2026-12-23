package cn.byfragments.resume.observability;

import jakarta.servlet.http.HttpServletResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;

@Component
public record ModelProxy(ModelProvider provider, Optional<SlsArchive> archive) {
    public void forward(String path, byte[] body, HttpServletResponse response) throws IOException {
        if (archive.isPresent() && path.equals("/v1/messages")) {
            String id = UUID.randomUUID().toString();
            response.setHeader("request-id", id);
            archive.get().request(id, body);
        }
        try (var upstream = provider.send(path, body)) {
            var type = upstream.getHeaders().getContentType();
            response.setStatus(upstream.getStatusCode().value());
            response.setContentType(type == null ? MediaType.APPLICATION_JSON_VALUE : type.toString());
            var out = response.getOutputStream();
            var in = upstream.getBody();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) != -1;) {
                out.write(buffer, 0, n);
                out.flush();
            }
        }
    }

    public void logs(JsonNode batch) {
        archive.ifPresent(store -> store.responses(batch));
    }
}
