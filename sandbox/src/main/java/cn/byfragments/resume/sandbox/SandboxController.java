package cn.byfragments.resume.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.net.InetAddress;
import java.util.List;

import static org.springframework.http.HttpStatus.*;

@RestController
record SandboxController(Cccc cccc, Transcript transcript, Hooks hooks, TeamSettings settings) {
    private static final String HOOK = "/hook/{role}/{pid}";

    @ModelAttribute
    void authorize(HttpServletRequest request) throws IOException {
        if (HOOK.equals(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))) {
            if (!InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress())
                throw new ResponseStatusException(FORBIDDEN);
        } else if (!("Bearer " + settings.token()).equals(request.getHeader("Authorization"))) {
            throw new ResponseStatusException(UNAUTHORIZED);
        }
    }

    @GetMapping("/members")
    List<ObjectNode> members() throws IOException {
        return cccc.members();
    }

    @GetMapping("/messages")
    List<ObjectNode> messages() throws IOException {
        return cccc.messages();
    }

    @GetMapping("/activity")
    List<ObjectNode> activity() {
        return transcript.snapshot();
    }

    @PostMapping("/send")
    @ResponseStatus(NO_CONTENT)
    void send(@RequestBody JsonNode message) throws IOException {
        cccc.send(message);
    }

    @PostMapping("/stop")
    @ResponseStatus(NO_CONTENT)
    void stop() throws IOException {
        cccc.stop();
    }

    @PostMapping(HOOK)
    ResponseEntity<Void> hook(@PathVariable String role, @PathVariable long pid, @RequestBody ObjectNode event) {
        if (!Cccc.ROLES.contains(role)) throw new ResponseStatusException(BAD_REQUEST);
        return ResponseEntity.status(hooks.handle(role, pid, event) ? OK : NO_CONTENT).build();
    }

    @ExceptionHandler(SecurityException.class)
    @ResponseStatus(FORBIDDEN)
    void denied() {}

    @ExceptionHandler
    @ResponseStatus(BAD_GATEWAY)
    void failed(IOException error) {
        System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR, "CCCC 请求失败", error);
    }
}
