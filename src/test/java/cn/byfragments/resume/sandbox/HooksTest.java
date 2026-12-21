package cn.byfragments.resume.sandbox;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class HooksTest {
    private boolean can(String role,String tool,String path) {
        return Hooks.allowed(role,"test",tool,Cccc.JSON.createObjectNode().put("file_path",path));
    }

    @Test void roleAndSessionBoundaries() {
        assertTrue(can("advisor","Read","draft/resume.html"));
        assertTrue(can("editor","Read","/work/draft/resume.css"));
        assertTrue(can("reviewer","Read","/work/original/page-1.png"));
        assertTrue(can("designer","Read","/state/designer/projects/-work/test/tool-results/cache.png"));
        assertFalse(can("designer","Read","/state/editor/projects/-work/test/tool-results/cache.png"));
        assertFalse(can("designer","Read","/work/../bridge/history.json"));
        assertFalse(can("designer","Write","/work/original/page-1.png"));
        assertTrue(can("designer","Write","/work/tmp/test.txt"));
        assertTrue(can("designer","Edit","/work/draft/resume.css"));
        assertTrue(can("editor","Edit","/work/draft/resume.html"));
        assertFalse(can("editor","Edit","/work/draft/resume.css"));
        assertFalse(can("reviewer","Write","/work/draft/resume.html"));
    }
}
