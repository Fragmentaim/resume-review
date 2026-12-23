package cn.byfragments.resume.sandbox;

import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.*;

import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class HistoryTest {
    @Test
    void drainsQueuedDirectoriesOnceAndIgnoresUnrelatedFiles() throws Exception {
        Path ledger = Path.of("team/ledger.jsonl");
        var team = key("team", "ledger.jsonl", "other.jsonl");
        var editor = key("editor", "session.jsonl", "session.jsonl", "tmp");
        var designer = key("designer", "other.jsonl");
        var watch = mock(WatchService.class);
        when(watch.poll()).thenReturn(editor, designer, null);
        assertEquals(Set.of(ledger, Path.of("editor/session.jsonl"), Path.of("designer/other.jsonl")),
                History.pendingChanges(watch, team, ledger));
        for (var key : List.of(team, editor, designer)) verify(key).reset();
    }

    private WatchKey key(String directory, String... names) {
        var key = mock(WatchKey.class);
        when(key.watchable()).thenReturn(Path.of(directory));
        when(key.reset()).thenReturn(true);
        var events = new ArrayList<WatchEvent<?>>();
        for (String name : names) {
            WatchEvent<?> event = mock(WatchEvent.class);
            doReturn(ENTRY_MODIFY).when(event).kind();
            doReturn(Path.of(name)).when(event).context();
            events.add(event);
        }
        when(key.pollEvents()).thenReturn(events);
        return key;
    }
}
