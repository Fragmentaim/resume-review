package cn.byfragments.resume.observability;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;


import cn.byfragments.resume.common.Api;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.mock.web.MockHttpServletResponse;

class ModelProxyTest {
    @Test void forwardsSseUnchangedWithIndependentRequestIds() throws Exception {
        var archive = mock(SlsArchive.class);
        var stream = "event: test\r\ndata: 原文\r\n\r\ndata: [DONE]\n\n".getBytes(UTF_8);
        var proxy = new ModelProxy((path, body) -> {
            var upstream = new MockClientHttpResponse(stream, 200);
            upstream.getHeaders().setContentType(MediaType.TEXT_EVENT_STREAM);
            return upstream;
        }, Optional.of(archive));
        var first = new MockHttpServletResponse();
        var second = new MockHttpServletResponse();
        byte[] request = "{}".getBytes(UTF_8);
        proxy.forward("/v1/messages", request, first);
        proxy.forward("/v1/messages", request, second);
        assertArrayEquals(stream, first.getContentAsByteArray());
        assertNotEquals(UUID.fromString(first.getHeader("request-id")), UUID.fromString(second.getHeader("request-id")));
        verify(archive).request(first.getHeader("request-id"), request);
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500})
    void forwardsErrorAndClosesResponse(int status) throws Exception {
        byte[] error = "{\"error\":\"busy\"}".getBytes(UTF_8);
        var upstream = new MockClientHttpResponse(error, status) {
            boolean closed;
            @Override public void close() { closed = true; super.close(); }
        };
        var response = new MockHttpServletResponse();
        new ModelProxy((path, body) -> upstream, Optional.empty()).forward("/v1/messages", new byte[0], response);

        assertEquals(status, response.getStatus());
        assertEquals("application/json", response.getContentType());
        assertArrayEquals(error, response.getContentAsByteArray());
        assertTrue(upstream.closed);
    }

    @Test void mapsNativeSpanAndKeepsParallelRepliesSeparate() throws Exception {
        var row = Api.JSON.createObjectNode().put("spanName", "claude_code.llm_request")
                .put("spanId", "123456789abcdef0").put("attributes", """
                    {"request_id":"first","version.id":"v1","agent":"editor","input_tokens":301,
                     "output_tokens":36,"cache_read_tokens":200,"ttft_ms":5,"first_content_ms":328}
                    """);
        var run = SlsArchive.observation(row);
        assertEquals("first", run.get("id").asText());
        assertEquals("editor", run.at("/entries/0/role").asText());
        assertEquals(328, run.at("/entries/0/ttft").asInt());
        assertEquals(200, run.at("/entries/0/cached").asInt());
        var output = Api.JSON.createObjectNode().put("run_id","first").put("call_id","output")
                .put("part",0).put("parts",1).put("payload","\"第一轮\"");
        var other = output.deepCopy().put("run_id","second").put("payload","\"第二轮\"");
        var input = output.deepCopy().put("call_id","input").put("payload","[\"检查简历\"]");
        var detail = SlsArchive.detail("first", "123456789abcdef0", List.of(other,output,input));
        assertEquals("第一轮",detail.get("output").asText());
        assertEquals("检查简历",detail.at("/input/0").asText());
    }
}
