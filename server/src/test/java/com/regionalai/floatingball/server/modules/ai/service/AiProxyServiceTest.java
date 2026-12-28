package com.regionalai.floatingball.server.modules.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityProperties;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.modules.ai.dto.ChatRequest;
import com.regionalai.floatingball.server.modules.ai.dto.SpeechRequest;
import com.regionalai.floatingball.server.modules.audit.service.AuditService;
import com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig;
import com.regionalai.floatingball.server.modules.config.service.ConfigService;
import com.regionalai.floatingball.server.modules.device.entity.AiDevice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.lang.reflect.Constructor;
import javax.validation.Validation;
import javax.validation.ValidatorFactory;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AiProxyServiceTest {

    @Test
    void longAuditIdentityKeepsCompleteMessagesOnBothModelTransports() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode messages = mapper.readTree("[{\"role\":\"user\",\"content\":\"合成首次描述\"},"
            + "{\"role\":\"assistant\",\"content\":\"合成追问\"},"
            + "{\"role\":\"user\",\"content\":\"医生修订为四天；请结合上轮\"}]");
        String longIdentity = String.join("", Collections.nCopies(129, "院"));
        try (ValidatorFactory validators = Validation.buildDefaultValidatorFactory()) {
            for (boolean stream : new boolean[] {false, true}) {
                RestTemplate rest = new RestTemplate();
                MockRestServiceServer upstream = MockRestServiceServer.createServer(rest);
                ConfigService configs = mock(ConfigService.class);
                when(configs.resolveByDevice(any(AiDevice.class))).thenReturn(resolvedChatConfig());
                AiProxyService service = new AiProxyService(configs, mock(AuditService.class), rest, mapper,
                    new OutboundSecurityService(new OutboundSecurityProperties()), Runnable::run);
                ChatRequest request = chatRequest(stream);
                request.setSourceModule("chat_panel");
                request.setDoctorId(longIdentity);
                request.setDoctorName(longIdentity);
                request.setHisOrgId(longIdentity);
                request.setHisOrgName(longIdentity);
                request.setMessages(mapper.convertValue(messages, new TypeReference<List<Map<String, Object>>>() {}));
                assertThat(validators.getValidator().validate(request)).isEmpty();
                upstream.expect(requestTo("http://127.0.0.1:18080/chat/completions"))
                    .andExpect(outgoing -> {
                        JsonNode body = mapper.readTree(((MockClientHttpRequest) outgoing).getBodyAsBytes());
                        assertThat(body.get("messages")).isEqualTo(messages);
                        assertThat(body.toString()).doesNotContain(longIdentity);
                    })
                    .andRespond(stream
                        ? withSuccess("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n", MediaType.TEXT_EVENT_STREAM)
                        : withSuccess("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}", MediaType.APPLICATION_JSON));
                if (stream) service.chatStream(new AiDevice(), request);
                else assertThat(service.chat(new AiDevice(), request)).isEqualTo("ok");
                upstream.verify();
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void chatShouldPersistServerMeasuredLatencyAndBusinessContext() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer upstream = MockRestServiceServer.createServer(restTemplate);
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        OutboundSecurityProperties properties = new OutboundSecurityProperties();
        AiProxyService service = new AiProxyService(
            configService,
            auditService,
            restTemplate,
            new ObjectMapper(),
            new OutboundSecurityService(properties),
            Runnable::run
        );
        ResolvedAiConfig config = resolvedChatConfig();
        when(configService.resolveByDevice(any(AiDevice.class))).thenReturn(config);
        upstream.expect(requestTo("http://127.0.0.1:18080/chat/completions"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.chat_template_kwargs").doesNotExist())
            .andRespond(withSuccess("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}", MediaType.APPLICATION_JSON));

        ChatRequest request = chatRequest(false);
        request.setDoctorId("doctor-1");
        request.setDoctorName("张医生");
        request.setHisOrgId("his-1");
        request.setHisOrgName("社区医院");
        String response = service.chat(new AiDevice(), request);

        assertThat(response).isEqualTo("ok");
        org.mockito.ArgumentCaptor<Object> payloadCaptor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(auditService).saveSystemLog(
            any(AiDevice.class),
            eq("ai_proxy"),
            eq("ai"),
            eq("assess_medication_with_current_information"),
            payloadCaptor.capture(),
            eq(true)
        );
        Map<String, Object> auditPayload = (Map<String, Object>) payloadCaptor.getValue();
        assertThat(auditPayload).containsEntry("doctorId", "doctor-1");
        assertThat(auditPayload).containsEntry("doctorName", "张医生");
        assertThat(auditPayload).containsEntry("hisOrgId", "his-1");
        assertThat(auditPayload).containsEntry("hisOrgName", "社区医院");
        assertThat((Map<String, Object>) auditPayload.get("requestBody"))
            .doesNotContainKeys("doctorId", "doctorName", "hisOrgId", "hisOrgName");
        assertThat(auditPayload).containsEntry("provider", "dashscope");
        assertThat(auditPayload).containsEntry("model", "qwen-plus");
        assertThat(auditPayload).containsEntry("action", "assess_medication_with_current_information");
        assertThat(auditPayload).containsEntry("title", "医生主动基于现有信息评估用药");
        assertThat((Long) auditPayload.get("durationMs")).isGreaterThanOrEqualTo(0L);
        assertThat(auditPayload.get("firstTokenMs")).isNull();
        upstream.verify();
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void forwardsTheRequestedResponseFormatAndPreservesTheSamplingSettings(boolean stream) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RestTemplate rest = new RestTemplate();
        MockRestServiceServer upstream = MockRestServiceServer.createServer(rest);
        ConfigService configs = mock(ConfigService.class);
        when(configs.resolveByDevice(any(AiDevice.class))).thenReturn(resolvedChatConfig());
        AiProxyService service = new AiProxyService(configs, mock(AuditService.class), rest, mapper,
            new OutboundSecurityService(new OutboundSecurityProperties()), Runnable::run);

        String schemaFormat = "{\"type\":\"json_schema\",\"json_schema\":{\"name\":\"note\",\"strict\":true,"
            + "\"schema\":{\"type\":\"object\",\"required\":[\"history\"],\"additionalProperties\":false,"
            + "\"properties\":{\"history\":{\"type\":\"string\",\"enum\":[\"synthetic\"]}}}}}";
        for (String format : new String[] { null, "null", "{\"type\":\"text\"}", "{\"type\":\"json_object\"}", schemaFormat }) {
            ObjectNode body = mapper.valueToTree(chatRequest(stream));
            body.remove("response_format");
            body.put("temperature", 0.0);
            if (format != null) body.set("response_format", mapper.readTree(format));
            ChatRequest request = mapper.treeToValue(body, ChatRequest.class);

            upstream.reset();
            upstream.expect(requestTo("http://127.0.0.1:18080/chat/completions"))
                .andExpect(outgoing -> {
                    JsonNode sent = mapper.readTree(((MockClientHttpRequest) outgoing).getBodyAsBytes());
                    assertThat(sent.get("temperature")).isEqualTo(body.get("temperature"));
                    assertThat(sent.get("stream")).isEqualTo(body.get("stream"));
                    if (body.hasNonNull("response_format")) {
                        assertThat(sent.get("response_format")).isEqualTo(body.get("response_format"));
                    } else {
                        assertThat(sent.has("response_format")).isFalse();
                    }
                })
                .andRespond(stream
                    ? withSuccess("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n", MediaType.TEXT_EVENT_STREAM)
                    : withSuccess("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}", MediaType.APPLICATION_JSON));
            if (stream) service.chatStream(new AiDevice(), request);
            else assertThat(service.chat(new AiDevice(), request)).isEqualTo("ok");
            upstream.verify();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "{\"type\":\"custom\"}", "{\"type\":\"json_schema\",\"json_schema\":[]}" })
    void rejectsInvalidResponseFormatBeforeContactingTheUpstream(String format) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ConfigService configs = mock(ConfigService.class);
        when(configs.resolveByDevice(any(AiDevice.class))).thenReturn(resolvedChatConfig());
        AiProxyService service = newService(configs, mock(AuditService.class));
        ChatRequest request = chatRequest(false);
        request.setResponseFormat((ObjectNode) mapper.readTree(format));
        assertThatThrownBy(() -> service.chat(new AiDevice(), request))
            .isInstanceOf(BusinessException.class).hasMessageContaining("response_format");
        request.setStream(true);
        assertThatThrownBy(() -> service.chatStream(new AiDevice(), request))
            .isInstanceOf(BusinessException.class).hasMessageContaining("response_format");
    }

    @Test
    void qwen3ChatShouldApplyConfiguredThinkingToTheUpstreamTemplate() {
        RestTemplate rest = new RestTemplate();
        MockRestServiceServer upstream = MockRestServiceServer.createServer(rest);
        ConfigService configs = mock(ConfigService.class);
        AiProxyService service = new AiProxyService(configs, mock(AuditService.class), rest,
            new ObjectMapper(), new OutboundSecurityService(new OutboundSecurityProperties()), Runnable::run);
        ResolvedAiConfig config = resolvedChatConfig();
        config.setModel("Qwen3-32B");
        config.setEnableThinking(false);
        when(configs.resolveByDevice(any(AiDevice.class))).thenReturn(config);
        upstream.expect(requestTo("http://127.0.0.1:18080/chat/completions"))
            .andExpect(jsonPath("$.enable_thinking").value(false))
            .andExpect(jsonPath("$.chat_template_kwargs.enable_thinking").value(false))
            .andRespond(withSuccess("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}", MediaType.APPLICATION_JSON));
        assertThat(service.chat(new AiDevice(), chatRequest(false))).isEqualTo("ok");
        upstream.verify();
    }

    @Test
    void deepSeekOfficialApiShouldHonorThinkingAcrossProfilesAndTransports() {
        for (String profile : new String[] {"default", "fast", "reviewer"}) {
            for (boolean stream : new boolean[] {false, true}) {
                for (boolean thinking : new boolean[] {false, true}) {
                    RestTemplate rest = new RestTemplate();
                    MockRestServiceServer upstream = MockRestServiceServer.createServer(rest);
                    ConfigService configs = mock(ConfigService.class);
                    ResolvedAiConfig config = resolvedChatConfig();
                    config.setBaseUrl("https://api.deepseek.com");
                    config.setModel("deepseek-v4-pro");
                    config.setFastModel("deepseek-flash");
                    config.setReviewerEnabled(true);
                    config.setReviewerBaseUrl("https://api.deepseek.com/v1");
                    config.setReviewerApiKey("test-reviewer-key");
                    config.setReviewerModel("deepseek-flash");
                    config.setEnableThinking(thinking);
                    when(configs.resolveByDevice(any(AiDevice.class))).thenReturn(config);
                    AiProxyService service = new AiProxyService(configs, mock(AuditService.class), rest,
                        new ObjectMapper(), offlineOutboundSecurity(), Runnable::run);
                    ChatRequest request = chatRequest(stream);
                    request.setConfigProfile(profile);
                    String url = "reviewer".equals(profile)
                        ? "https://api.deepseek.com/v1/chat/completions" : "https://api.deepseek.com/chat/completions";
                    upstream.expect(requestTo(url))
                        .andExpect(jsonPath("$.thinking.type").value(thinking ? "enabled" : "disabled"))
                        .andExpect(jsonPath("$.enable_thinking").doesNotExist())
                        .andExpect(jsonPath("$.chat_template_kwargs").doesNotExist())
                        .andExpect(jsonPath("$.stream").value(stream))
                        .andRespond(stream
                            ? withSuccess("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n", MediaType.TEXT_EVENT_STREAM)
                            : withSuccess("{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"ok\"}}]}", MediaType.APPLICATION_JSON));
                    if (stream) service.chatStream(new AiDevice(), request);
                    else assertThat(service.chat(new AiDevice(), request)).isEqualTo("ok");
                    upstream.verify();
                }
            }
        }
    }

    @Test
    void deepSeekConnectionTestShouldDisableThinkingUsingOfficialProtocol() {
        RestTemplate rest = new RestTemplate();
        MockRestServiceServer upstream = MockRestServiceServer.createServer(rest);
        AiProxyService service = new AiProxyService(mock(ConfigService.class), mock(AuditService.class), rest,
            new ObjectMapper(), offlineOutboundSecurity(), Runnable::run);
        upstream.expect(requestTo("https://api.deepseek.com/v1/chat/completions"))
            .andExpect(jsonPath("$.thinking.type").value("disabled"))
            .andExpect(jsonPath("$.max_tokens").value(4096))
            .andRespond(withSuccess("{\"choices\":[{\"message\":{\"content\":\"测试成功\"}}]}", MediaType.APPLICATION_JSON));
        assertThat(service.testChatConnection("https://api.deepseek.com/v1/", "test-key", "deepseek-flash", false))
            .isEqualTo("测试成功");
        upstream.verify();
    }

    @Test
    void thirdPartyDeepSeekModelsShouldKeepTheirExistingProtocol() {
        for (String baseUrl : new String[] {"http://127.0.0.1:18080/v1", "https://api.deepseek.com.example/v1"}) {
            RestTemplate rest = new RestTemplate();
            MockRestServiceServer upstream = MockRestServiceServer.createServer(rest);
            AiProxyService service = new AiProxyService(mock(ConfigService.class), mock(AuditService.class), rest,
                new ObjectMapper(), offlineOutboundSecurity(), Runnable::run);
            upstream.expect(requestTo(baseUrl + "/chat/completions"))
                .andExpect(jsonPath("$.enable_thinking").value(false))
                .andExpect(jsonPath("$.thinking").doesNotExist())
                .andRespond(withSuccess("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}", MediaType.APPLICATION_JSON));
            assertThat(service.testChatConnection(baseUrl, "test-key", "deepseek-flash", false)).isEqualTo("ok");
            upstream.verify();
        }
    }

    @Test
    void qwen3StreamingShouldApplyTheSameTemplateFlagForNamespacedModels() {
        RestTemplate rest = new RestTemplate();
        MockRestServiceServer upstream = MockRestServiceServer.createServer(rest);
        ConfigService configs = mock(ConfigService.class);
        AiProxyService service = new AiProxyService(configs, mock(AuditService.class), rest,
            new ObjectMapper(), new OutboundSecurityService(new OutboundSecurityProperties()), Runnable::run);
        ResolvedAiConfig config = resolvedChatConfig();
        config.setModel("Qwen/Qwen3-32B");
        config.setEnableThinking(true);
        when(configs.resolveByDevice(any(AiDevice.class))).thenReturn(config);
        upstream.expect(requestTo("http://127.0.0.1:18080/chat/completions"))
            .andExpect(jsonPath("$.stream").value(true))
            .andExpect(jsonPath("$.chat_template_kwargs.enable_thinking").value(true))
            .andRespond(withSuccess("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n", MediaType.TEXT_EVENT_STREAM));
        service.chatStream(new AiDevice(), chatRequest(true));
        upstream.verify();
    }

    @Test
    @SuppressWarnings("unchecked")
    void chatStreamShouldPersistFirstTokenAndTotalLatency() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer upstream = MockRestServiceServer.createServer(restTemplate);
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        AiProxyService service = new AiProxyService(
            configService,
            auditService,
            restTemplate,
            new ObjectMapper(),
            new OutboundSecurityService(new OutboundSecurityProperties()),
            Runnable::run
        );
        when(configService.resolveByDevice(any(AiDevice.class))).thenReturn(resolvedChatConfig());
        upstream.expect(requestTo("http://127.0.0.1:18080/chat/completions"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess(
                "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\ndata: [DONE]\n\n",
                MediaType.TEXT_EVENT_STREAM
            ));

        ChatRequest request = chatRequest(true);
        request.setDoctorName("流式医生");
        request.setHisOrgId("his-stream");
        service.chatStream(new AiDevice(), request);

        org.mockito.ArgumentCaptor<Object> payloadCaptor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(auditService).saveSystemLog(
            any(AiDevice.class),
            eq("ai_proxy"),
            eq("ai"),
            eq("assess_medication_with_current_information"),
            payloadCaptor.capture(),
            eq(true)
        );
        Map<String, Object> auditPayload = (Map<String, Object>) payloadCaptor.getValue();
        assertThat(auditPayload).containsEntry("doctorName", "流式医生");
        assertThat(auditPayload).containsEntry("hisOrgId", "his-stream");
        assertThat((Map<String, Object>) auditPayload.get("requestBody"))
            .doesNotContainKeys("doctorName", "hisOrgId");
        assertThat((Long) auditPayload.get("firstTokenMs")).isGreaterThanOrEqualTo(0L);
        assertThat((Long) auditPayload.get("durationMs"))
            .isGreaterThanOrEqualTo((Long) auditPayload.get("firstTokenMs"));
        upstream.verify();
    }

    @Test
    void resolveChatConfigUsesReviewerOverrides() {
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        AiProxyService service = newService(configService, auditService);

        ResolvedAiConfig resolved = new ResolvedAiConfig();
        resolved.setBaseUrl("https://main.example/v1");
        resolved.setApiKey("main-key");
        resolved.setModel("main-model");
        resolved.setReviewerEnabled(Boolean.TRUE);
        resolved.setReviewerBaseUrl("https://reviewer.example/v1");
        resolved.setReviewerApiKey("reviewer-key");
        resolved.setReviewerModel("reviewer-model");
        resolved.setEnableThinking(Boolean.TRUE);
        when(configService.resolveByDevice(any(AiDevice.class))).thenReturn(resolved);

        ChatRequest request = new ChatRequest();
        request.setConfigProfile("reviewer");

        Object upstream = ReflectionTestUtils.invokeMethod(service, "resolveChatConfig", new AiDevice(), request);

        assertThat(ReflectionTestUtils.getField(upstream, "baseUrl")).isEqualTo("https://reviewer.example/v1");
        assertThat(ReflectionTestUtils.getField(upstream, "apiKey")).isEqualTo("reviewer-key");
        assertThat(ReflectionTestUtils.getField(upstream, "model")).isEqualTo("reviewer-model");
        assertThat(ReflectionTestUtils.getField(upstream, "enableThinking")).isEqualTo(true);
    }

    @Test
    void resolveChatConfigUsesFastModelWhenRequested() {
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        AiProxyService service = newService(configService, auditService);

        ResolvedAiConfig resolved = new ResolvedAiConfig();
        resolved.setBaseUrl("https://main.example/v1");
        resolved.setApiKey("main-key");
        resolved.setModel("main-model");
        resolved.setFastModel("fast-model");
        resolved.setEnableThinking(Boolean.TRUE);
        when(configService.resolveByDevice(any(AiDevice.class))).thenReturn(resolved);

        ChatRequest request = new ChatRequest();
        request.setConfigProfile("fast");

        Object upstream = ReflectionTestUtils.invokeMethod(service, "resolveChatConfig", new AiDevice(), request);

        assertThat(ReflectionTestUtils.getField(upstream, "baseUrl")).isEqualTo("https://main.example/v1");
        assertThat(ReflectionTestUtils.getField(upstream, "apiKey")).isEqualTo("main-key");
        assertThat(ReflectionTestUtils.getField(upstream, "model")).isEqualTo("fast-model");
        assertThat(ReflectionTestUtils.getField(upstream, "enableThinking")).isEqualTo(true);
    }

    @Test
    void resolveChatConfigFastProfileFallsBackToMainModel() {
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        AiProxyService service = newService(configService, auditService);

        ResolvedAiConfig resolved = new ResolvedAiConfig();
        resolved.setBaseUrl("https://main.example/v1");
        resolved.setApiKey("main-key");
        resolved.setModel("main-model");
        resolved.setEnableThinking(Boolean.TRUE);
        when(configService.resolveByDevice(any(AiDevice.class))).thenReturn(resolved);

        ChatRequest request = new ChatRequest();
        request.setConfigProfile("fast");

        Object upstream = ReflectionTestUtils.invokeMethod(service, "resolveChatConfig", new AiDevice(), request);

        assertThat(ReflectionTestUtils.getField(upstream, "model")).isEqualTo("main-model");
        assertThat(ReflectionTestUtils.getField(upstream, "enableThinking")).isEqualTo(true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildChatPayloadShouldCarryEnableThinkingFlag() {
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        AiProxyService service = newService(configService, auditService);

        Map<String, Object> payload = (Map<String, Object>) ReflectionTestUtils.invokeMethod(
            service,
            "buildChatPayload",
            "https://provider.example/v1",
            "main-model",
            Collections.<Map<String, Object>>emptyList(),
            Boolean.FALSE,
            null,
            true,
            null
        );

        assertThat(payload).containsEntry("enable_thinking", true);
        assertThat(payload).containsEntry("stream", false);
        assertThat(payload).containsEntry("model", "main-model");
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildChatPayloadShouldIncludeSearchOnlyWhenEnabled() {
        AiProxyService service = newService(mock(ConfigService.class), mock(AuditService.class));

        ChatRequest request = new ChatRequest();
        request.setEnableSearch(true);
        request.setStream(true);
        request.setScene("chat-stream");
        request.setSourceModule("chat_panel");
        Map<String, Object> enabledPayload = (Map<String, Object>) ReflectionTestUtils.invokeMethod(
            service,
            "buildChatPayload",
            "https://provider.example/v1",
            "main-model",
            Collections.<Map<String, Object>>emptyList(),
            Boolean.TRUE,
            null,
            false,
            request
        );
        request.setEnableSearch(false);
        Map<String, Object> disabledPayload = (Map<String, Object>) ReflectionTestUtils.invokeMethod(
            service,
            "buildChatPayload",
            "https://provider.example/v1",
            "main-model",
            Collections.<Map<String, Object>>emptyList(),
            Boolean.TRUE,
            null,
            false,
            request
        );

        assertThat(enabledPayload).containsEntry("enable_search", true);
        assertThat(disabledPayload).doesNotContainKey("enable_search");
    }

    @Test
    void shouldEnableWebSearchOnlyForAssistantStreamingRequests() {
        AiProxyService service = newService(mock(ConfigService.class), mock(AuditService.class));
        ChatRequest request = new ChatRequest();
        request.setEnableSearch(Boolean.TRUE);
        request.setStream(Boolean.TRUE);
        request.setScene("chat-stream");
        request.setSourceModule("chat_panel");

        assertThat((Boolean) ReflectionTestUtils.invokeMethod(service, "shouldEnableWebSearch", request)).isTrue();

        request.setScene("voice-intent-recognition");
        assertThat((Boolean) ReflectionTestUtils.invokeMethod(service, "shouldEnableWebSearch", request)).isFalse();

        request.setScene("chat-stream");
        request.setStream(Boolean.FALSE);
        assertThat((Boolean) ReflectionTestUtils.invokeMethod(service, "shouldEnableWebSearch", request)).isFalse();
    }

    @Test
    void resolveChatConfigFallsBackToDefaultWhenReviewerOverridesMissing() {
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        AiProxyService service = newService(configService, auditService);

        ResolvedAiConfig resolved = new ResolvedAiConfig();
        resolved.setBaseUrl("https://main.example/v1");
        resolved.setApiKey("main-key");
        resolved.setModel("main-model");
        resolved.setReviewerEnabled(Boolean.TRUE);
        when(configService.resolveByDevice(any(AiDevice.class))).thenReturn(resolved);

        ChatRequest request = new ChatRequest();
        request.setConfigProfile("reviewer");

        Object upstream = ReflectionTestUtils.invokeMethod(service, "resolveChatConfig", new AiDevice(), request);

        assertThat(ReflectionTestUtils.getField(upstream, "baseUrl")).isEqualTo("https://main.example/v1");
        assertThat(ReflectionTestUtils.getField(upstream, "apiKey")).isEqualTo("main-key");
        assertThat(ReflectionTestUtils.getField(upstream, "model")).isEqualTo("main-model");
    }

    @Test
    void resolveChatConfigRejectsReviewerProfileWhenDisabled() {
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        AiProxyService service = newService(configService, auditService);

        ResolvedAiConfig resolved = new ResolvedAiConfig();
        resolved.setBaseUrl("https://main.example/v1");
        resolved.setApiKey("main-key");
        resolved.setModel("main-model");
        resolved.setReviewerEnabled(Boolean.FALSE);
        when(configService.resolveByDevice(any(AiDevice.class))).thenReturn(resolved);

        ChatRequest request = new ChatRequest();
        request.setConfigProfile("reviewer");

        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "resolveChatConfig", new AiDevice(), request))
            .isInstanceOf(BusinessException.class)
            .hasMessage("当前设备未开启独立审查 AI");
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildSpeechLogPayloadShouldNotContainRawAudio() throws Exception {
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        AiProxyService service = newService(configService, auditService);

        SpeechRequest request = new SpeechRequest();
        request.setAudio("BASE64_AUDIO_SHOULD_NOT_BE_LOGGED");
        request.setTraceId("TRACE001");
        request.setSourceModule("llm");
        request.setSessionId("SESSION001");
        request.setMimeType("audio/webm");
        request.setFormat("webm");
        request.setFileName("speech.webm");
        request.setScene("chat-input");

        Class<?> preparedSpeechFileClass = Class.forName("com.regionalai.floatingball.server.modules.ai.service.AiProxyService$PreparedSpeechFile");
        Constructor<?> constructor = preparedSpeechFileClass.getDeclaredConstructor(
            byte[].class,
            byte[].class,
            String.class,
            String.class,
            String.class,
            String.class,
            boolean.class
        );
        constructor.setAccessible(true);
        Object preparedFile = constructor.newInstance(
            "source-audio".getBytes(StandardCharsets.UTF_8),
            "upload-audio".getBytes(StandardCharsets.UTF_8),
            "audio/webm",
            "audio/webm",
            "speech.webm",
            "speech.webm",
            false
        );

        Map<String, Object> payload = (Map<String, Object>) ReflectionTestUtils.invokeMethod(
            service,
            "buildSpeechLogPayload",
            request,
            preparedFile,
            "https://speech.example/v1",
            "whisper-1",
            "ok",
            true,
            null,
            "{\"text\":\"ok\"}"
        );

        Map<String, Object> requestBody = (Map<String, Object>) payload.get("requestBody");
        assertThat(requestBody).doesNotContainKey("audio");
        assertThat(requestBody).containsEntry("fileName", "speech.webm");
        assertThat(requestBody).containsEntry("sourceAudioSize", 12);
    }

    @Test
    void resolveAudioApiKeyShouldPreferSpeechKeyAndFallbackToMainKey() {
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        AiProxyService service = newService(configService, auditService);

        ResolvedAiConfig resolved = new ResolvedAiConfig();
        resolved.setApiKey("main-key");
        resolved.setAudioApiKey("speech-key");

        String speechKey = ReflectionTestUtils.invokeMethod(service, "resolveAudioApiKey", resolved);
        assertThat(speechKey).isEqualTo("speech-key");

        resolved.setAudioApiKey("");
        String fallbackKey = ReflectionTestUtils.invokeMethod(service, "resolveAudioApiKey", resolved);
        assertThat(fallbackKey).isEqualTo("main-key");
    }

    @Test
    void dashScopeSpeechShouldNormalizeEndpointAndLegacyModel() {
        ConfigService configService = mock(ConfigService.class);
        AuditService auditService = mock(AuditService.class);
        AiProxyService service = newService(configService, auditService);

        ResolvedAiConfig resolved = new ResolvedAiConfig();
        resolved.setSpeechProvider("aliyun-dashscope");
        resolved.setAudioModel("paraformer-realtime-v2");

        String model = ReflectionTestUtils.invokeMethod(service, "resolveAudioModel", resolved);
        String endpoint = ReflectionTestUtils.invokeMethod(service, "buildDashScopeSpeechEndpoint", "https://dashscope.aliyuncs.com");

        assertThat(model).isEqualTo("qwen3-asr-flash");
        assertThat(endpoint).isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions");
    }

    @Test
    void testSpeechConnectionShouldCallDashScopeWithSilentAudio() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer upstream = MockRestServiceServer.createServer(restTemplate);
        OutboundSecurityProperties properties = new OutboundSecurityProperties();
        AiProxyService service = new AiProxyService(
            mock(ConfigService.class),
            mock(AuditService.class),
            restTemplate,
            new ObjectMapper(),
            new OutboundSecurityService(properties),
            Runnable::run
        );

        upstream.expect(requestTo("http://127.0.0.1:18080/compatible-mode/v1/chat/completions"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer speech-key"))
            .andExpect(jsonPath("$.model").value("qwen3-asr-flash"))
            .andExpect(jsonPath("$.messages[0].content[0].input_audio.data").exists())
            .andRespond(withSuccess("{\"choices\":[]}", MediaType.APPLICATION_JSON));

        String result = service.testSpeechConnection(
            "aliyun-dashscope",
            "http://127.0.0.1:18080/compatible-mode/v1",
            "speech-key",
            "qwen3-asr-flash"
        );

        assertThat(result).isEqualTo("批量转写模型可用");
        upstream.verify();
    }

    private AiProxyService newService(ConfigService configService, AuditService auditService) {
        return new AiProxyService(
            configService,
            auditService,
            new RestTemplate(),
            new ObjectMapper(),
            mock(OutboundSecurityService.class),
            Runnable::run
        );
    }

    private OutboundSecurityService offlineOutboundSecurity() {
        // MockRestServiceServer handles transport; avoid DNS in provider protocol tests.
        return new OutboundSecurityService(new OutboundSecurityProperties()) {
            @Override
            public java.net.URI validateHttpUrl(String rawUrl, String operation) {
                return java.net.URI.create(rawUrl);
            }
        };
    }

    private ResolvedAiConfig resolvedChatConfig() {
        ResolvedAiConfig config = new ResolvedAiConfig();
        config.setProvider("dashscope");
        config.setBaseUrl("http://127.0.0.1:18080");
        config.setApiKey("test-key");
        config.setModel("qwen-plus");
        return config;
    }

    private ChatRequest chatRequest(boolean stream) {
        ChatRequest request = new ChatRequest();
        request.setMessages(Collections.<Map<String, Object>>singletonList(
            Collections.<String, Object>singletonMap("role", "user")
        ));
        request.setStream(stream);
        request.setScene("current-information-medication");
        request.setSourceModule("voice_treatment_recommendation");
        request.setOperationAction("assess_medication_with_current_information");
        request.setOperationTitle("医生主动基于现有信息评估用药");
        request.setTraceId("trace-latency-test");
        return request;
    }
}
