package com.regionalai.floatingball.server.modules.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityProperties;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.modules.ai.dto.ChatRequest;
import com.regionalai.floatingball.server.modules.audit.service.AuditService;
import com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig;
import com.regionalai.floatingball.server.modules.config.service.ConfigService;
import com.regionalai.floatingball.server.modules.device.entity.AiDevice;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class AiStreamContractTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void productionProxyConsumesAllSharedSseFixturesAndAuditsBeforeDone() throws Exception {
        JsonNode cases = mapper.readTree(getClass().getResourceAsStream("/fixtures/ai-runtime.fixture.json")).get("cases");
        for (JsonNode sample : cases) {
            if (!"chat-sse".equals(sample.at("/input/protocol").asText())) continue;
            String id = sample.get("id").asText();
            RestTemplate rest = new RestTemplate();
            MockRestServiceServer upstream = MockRestServiceServer.createServer(rest);
            AuditService audit = mock(AuditService.class);
            List<Runnable> queue = new ArrayList<Runnable>();
            AiProxyService service = service(rest, audit, queue);
            upstream.expect(requestTo("http://127.0.0.1:18400/chat/completions"))
                .andRespond(withStatus(HttpStatus.valueOf(sample.at("/input/httpStatus").asInt()))
                    .contentType(MediaType.parseMediaType(sample.at("/input/contentType").asText()))
                    .body(sample.at("/input/body").asText()));
            SseEmitter emitter = service.chatStream(new AiDevice(), request());
            AtomicReference<Map<String, Object>> captured = new AtomicReference<Map<String, Object>>();
            AtomicReference<Boolean> success = new AtomicReference<Boolean>();
            doAnswer(call -> {
                assertThat(sent(emitter)).as(id + " audit precedes DONE").doesNotContain("[DONE]");
                captured.set(call.getArgument(4)); success.set(call.getArgument(5)); return null;
            }).when(audit).saveSystemLog(any(), anyString(), anyString(), anyString(), any(), anyBoolean());
            queue.get(0).run(); upstream.verify();
            verify(audit, times(1)).saveSystemLog(any(), anyString(), anyString(), anyString(), any(), anyBoolean());
            boolean expectedSuccess = "success".equals(sample.at("/expected/outcome").asText());
            assertThat(success.get()).as(id).isEqualTo(expectedSuccess);
            assertThat(captured.get().get("responseText")).as(id).isEqualTo(sample.at("/expected/text").asText());
            assertThat(sent(emitter).contains("[DONE]")).as(id).isEqualTo(expectedSuccess);
        }
    }

    @Test
    void failedSuccessAuditNeverSendsDoneOrCallsModelAgain() {
        RestTemplate rest = new RestTemplate(); AuditService audit = mock(AuditService.class);
        MockRestServiceServer upstream = MockRestServiceServer.createServer(rest);
        List<Runnable> queue = new ArrayList<Runnable>();
        upstream.expect(requestTo("http://127.0.0.1:18400/chat/completions"))
            .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.TEXT_EVENT_STREAM)
                .body("data: {\"choices\":[{\"delta\":{\"content\":\"synthetic\"}}]}\n\ndata: [DONE]\n\n"));
        SseEmitter emitter = service(rest, audit, queue).chatStream(new AiDevice(), request());
        doThrow(new IllegalStateException("synthetic audit failure")).when(audit)
            .saveSystemLog(any(), anyString(), anyString(), anyString(), any(), anyBoolean());
        queue.get(0).run(); upstream.verify();
        assertThat(sent(emitter)).contains("error").doesNotContain("[DONE]");
        verify(audit, times(1)).saveSystemLog(any(), anyString(), anyString(), anyString(), any(), anyBoolean());
    }

    private AiProxyService service(RestTemplate rest, AuditService audit, List<Runnable> queue) {
        ConfigService configs = mock(ConfigService.class);
        ResolvedAiConfig config = new ResolvedAiConfig();
        config.setBaseUrl("http://127.0.0.1:18400"); config.setModel("synthetic"); config.setApiKey("synthetic");
        when(configs.resolveByDevice(any())).thenReturn(config);
        return new AiProxyService(configs, audit, rest, mapper, new OutboundSecurityService(new OutboundSecurityProperties()), queue::add);
    }
    private ChatRequest request() {
        ChatRequest request = new ChatRequest(); request.setStream(true);
        Map<String, Object> message = new HashMap<String, Object>(); message.put("role", "user"); message.put("content", "synthetic");
        request.setMessages(Collections.singletonList(message)); return request;
    }
    private String sent(SseEmitter emitter) {
        Collection<?> attempts = (Collection<?>) ReflectionTestUtils.getField(emitter, "earlySendAttempts");
        StringBuilder text = new StringBuilder();
        for (Object attempt : attempts) text.append((Object) ReflectionTestUtils.invokeMethod(attempt, "getData"));
        return text.toString();
    }
}
