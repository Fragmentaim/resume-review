package cn.byfragments.resume.team;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.common.Api;
import cn.byfragments.resume.common.ApiError;
import cn.byfragments.resume.parsing.PageQueue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.core.io.InputStreamResource;
import org.springframework.http.*;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import reactor.core.publisher.Flux;

import java.util.UUID;

@RestController
@RequestMapping("/api/versions/{id}/team")
record TeamController(TeamService teams, PageQueue queue) {
    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<ObjectNode>> events(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        return teams.owned(user, id).watch();
    }

    @GetMapping(value = "/preview", produces = MediaType.IMAGE_PNG_VALUE)
    InputStreamResource preview(@AuthenticationPrincipal User user, @PathVariable UUID id,
                                @RequestParam String revision, @RequestParam int page) throws Exception {
        return new InputStreamResource(teams.owned(user, id).drafts.preview(revision, page));
    }

    @PostMapping("/{action}")
    ResponseEntity<?> action(@AuthenticationPrincipal User user, @PathVariable UUID id,
                             @PathVariable String action, @RequestBody JsonNode input) throws Exception {
        var team = teams.owned(user, id);
        String revision = input.path("revision").asText("");
        switch (action) {
            case "send" -> team.send(input);
            case "stop" -> team.stop();
            case "ignore" -> {
                team.data.ignore(Api.id(input.path("id").asText()), input.path("ignored").asBoolean());
                team.changed(TeamSession.Part.ANNOTATIONS);
            }
            case "accept", "reject" -> {
                team.drafts.decide(revision, action.equals("accept"));
                team.changed(TeamSession.Part.DRAFT);
            }
            case "commit" -> {
                var created = team.drafts.commit(revision);
                team.changed(TeamSession.Part.DRAFT);
                queue.queuePages(created.uploadedVersionId(), created.pages().size());
                return ResponseEntity.status(HttpStatus.CREATED).body(created);
            }
            default -> throw ApiError.notFound();
        }
        return ResponseEntity.noContent().build();
    }
}
