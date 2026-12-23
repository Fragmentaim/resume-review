package cn.byfragments.resume.team.controller;

import static org.springframework.http.HttpStatus.*;
import static org.springframework.web.context.request.RequestContextHolder.currentRequestAttributes;

import cn.byfragments.resume.account.User;
import cn.byfragments.resume.document.dto.SavedVersion;
import cn.byfragments.resume.team.service.TeamService;
import cn.byfragments.resume.team.service.TeamSession;

import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.UUID;

@RestController
@RequestMapping("/api/versions/{id}/team")
record TeamController(TeamService teams) {
    record Ignore(@NotNull(message = "missing_annotation") UUID id,
                  @NotNull(message = "missing_ignored") Boolean ignored) {}
    record Revision(@NotBlank(message = "missing_revision") String revision) {}

    @ModelAttribute(binding = false)
    TeamSession team(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        return teams.owned(user, id, currentRequestAttributes());
    }

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<ObjectNode>> events(TeamSession team) {
        return team.watch();
    }

    @GetMapping(value = "/preview", produces = MediaType.IMAGE_PNG_VALUE)
    InputStreamResource preview(TeamSession team, @RequestParam String revision, @RequestParam int page) throws IOException {
        return new InputStreamResource(team.drafts().preview(revision, page));
    }

    @PostMapping("/send")
    @ResponseStatus(NO_CONTENT)
    void send(TeamSession team, @RequestBody TeamSession.Message message) throws IOException {
        team.send(message);
    }

    @PostMapping("/stop")
    @ResponseStatus(NO_CONTENT)
    void stop(TeamSession team) throws IOException {
        team.stop();
    }

    @PostMapping("/ignore")
    @ResponseStatus(NO_CONTENT)
    void ignore(TeamSession team, @Valid @RequestBody Ignore input) {
        team.ignore(input.id(), input.ignored());
    }

    @PostMapping("/accept")
    @ResponseStatus(NO_CONTENT)
    void accept(TeamSession team, @Valid @RequestBody Revision input) throws IOException {
        team.decide(input.revision(), true);
    }

    @PostMapping("/reject")
    @ResponseStatus(NO_CONTENT)
    void reject(TeamSession team, @Valid @RequestBody Revision input) throws IOException {
        team.decide(input.revision(), false);
    }

    @PostMapping("/commit")
    @ResponseStatus(CREATED)
    SavedVersion commit(TeamSession team, @Valid @RequestBody Revision input) throws IOException {
        return teams.commit(team, input.revision());
    }
}
