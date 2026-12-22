package cn.byfragments.resume.sandbox;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "team.token=38df846b-2fee-4684-bd6e-af39e72abcf5")
@AutoConfigureMockMvc
class SandboxControllerTest {
    @MockitoBean Cccc cccc;
    @MockitoBean Hooks hooks;
    @Autowired MockMvc mvc;
    @Autowired TeamSettings settings;

    @Test
    void onlyAuthenticatedCommandsReachCccc() throws Exception {
        mvc.perform(get("/members")).andExpect(status().isUnauthorized());
        mvc.perform(post("/stop").header("Authorization", "Bearer wrong")).andExpect(status().isUnauthorized());
        verifyNoInteractions(cccc);
        String bearer = "Bearer " + settings.token();
        String json = "{\"role\":\"advisor\",\"text\":\"看看简历\"}";
        mvc.perform(post("/send").header("Authorization", bearer).contentType("application/json").content(json))
                .andExpect(status().isNoContent());
        verify(cccc).send(Cccc.JSON.readTree(json));
        mvc.perform(post("/stop").header("Authorization", bearer)).andExpect(status().isNoContent());
        verify(cccc).stop();
    }

    @Test
    void hooksRequireLoopbackEvenWithToken() throws Exception {
        var path = "/hook/editor/12";
        mvc.perform(post(path).header("Authorization", "Bearer " + settings.token())
                        .with(r -> { r.setRemoteAddr("172.20.0.7"); return r; })
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(hooks);
        when(hooks.handle(eq("editor"), eq(12L), any())).thenReturn(true, false).thenThrow(SecurityException.class);
        for (int expected : new int[] {200, 204, 403})
            mvc.perform(post(path).contentType("application/json").content("{}")).andExpect(status().is(expected));
    }
}
