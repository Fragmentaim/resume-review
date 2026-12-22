package cn.byfragments.resume.team;

import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.observability.Telemetry;
import cn.byfragments.resume.observability.ModelProxy;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCRequest;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.io.InputStream;

import static cn.byfragments.resume.common.Api.JSON;
import static org.springframework.http.HttpStatus.*;

@RestController
record TeamCallbackController(TeamProtocol protocol, Telemetry telemetry, ModelProxy proxy) {
    @ModelAttribute
    void checkRole(@PathVariable(required = false) String role) {
        if (role != null && !TeamProtocol.ROLES.contains(role)) throw ApiError.notFound();
    }

    @PostMapping("/v1/logs")
    JsonNode logs(@RequestBody JsonNode batch) {
        proxy.logs(batch);
        return JSON.createObjectNode();
    }

    @PostMapping("/changed")
    @ResponseStatus(NO_CONTENT)
    void changed(@RequestAttribute("sandboxTeam") TeamSession team) {
        team.changed(TeamSession.Part.HISTORY);
    }

    @PostMapping("/runtime/{role}")
    @ResponseStatus(NO_CONTENT)
    void runtime(@RequestAttribute("sandboxTeam") TeamSession team, @PathVariable String role,
                 @RequestBody JsonNode event) {
        telemetry.runtime(team.id(), role, event);
    }

    @PostMapping("/mcp/{role}")
    ResponseEntity<JSONRPCResponse> mcp(@RequestAttribute("sandboxTeam") TeamSession team,
                                        @PathVariable String role, InputStream input) throws IOException {
        int limit = 2 << 20;
        byte[] body = input.readNBytes(limit + 1);
        if (body.length > limit) return ResponseEntity.badRequest().build();
        var rpc = JSON.readTree(body);
        if (!rpc.isObject()) return ResponseEntity.badRequest().build();
        if (!rpc.has("id")) return ResponseEntity.accepted().build();
        return ResponseEntity.ok(protocol.respond(team, role, JSON.treeToValue(rpc, JSONRPCRequest.class)));
    }

    @PostMapping({"/model/{role}/v1/messages", "/model/{role}/v1/messages/{action:count_tokens}"})
    void model(@PathVariable(required = false) String action, @RequestBody byte[] body,
               HttpServletResponse response) throws IOException {
        String path = action == null ? "/v1/messages" : "/v1/messages/count_tokens";
        try {
            proxy.forward(path, body, response);
        } catch (IOException e) {
            if (response.isCommitted()) throw e;
            throw new ResponseStatusException(BAD_GATEWAY, "模型服务请求失败", e);
        }
    }

    @ExceptionHandler(JsonProcessingException.class)
    @ResponseStatus(BAD_REQUEST)
    void invalidRpc() {}
}
