package com.regionalai.floatingball.server.modules.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityProperties;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.modules.ai.service.AntDigitalLlmClient.AntDigitalRequestConfig;
import com.regionalai.floatingball.server.modules.ai.service.AntDigitalLlmClient.ChatOnceResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AntDigitalLlmClientTest {

    private static final String TEST_GATEWAY_URL = "http://127.0.0.1:18080/gateway-stream.do";
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void buildSignedFormParamsSupportsCamelAndSnakeInstanceKeyAndComputesHmacSha1() {
        AntDigitalLlmClient client = new AntDigitalLlmClient(objectMapper, permissiveSecurityService(), new RestTemplate());

        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("model", "DTMedicus-LLM");
        payload.put("stream", true);
        payload.put("messages", Collections.singletonList(Collections.singletonMap("role", "user")));

        AntDigitalRequestConfig camelConfig = sampleConfig(true);
        Map<String, String> camelParams = client.buildSignedFormParams(camelConfig, payload, "req-1", "2026-12-11T00:00:00Z");
        assertEquals("intellidoctor-skmedisaas-prod", camelParams.get("productInstanceId"));
        assertFalse(camelParams.containsKey("product_instance_id"));
        assertEquals("SKINTELLIDOCTOR", camelParams.get("_prod_code"));
        assertEquals("antdigital.intellidoctor.llm.sse.query", camelParams.get("method"));
        assertEquals("HmacSHA1", camelParams.get("sign_type"));
        assertNotNull(camelParams.get("sign"));

        AntDigitalRequestConfig snakeConfig = sampleConfig(false);
        Map<String, String> snakeParams = client.buildSignedFormParams(snakeConfig, payload, "req-1", "2026-12-11T00:00:00Z");
        assertEquals("intellidoctor-skmedisaas-prod", snakeParams.get("product_instance_id"));
        assertFalse(snakeParams.containsKey("productInstanceId"));
        assertEquals(AntDigitalLlmClient.computeSignature(snakeParams, "secret-key"), snakeParams.get("sign"));
    }

    @Test
    void chatOnceUnwrapsSingleFrameSseEnvelopeAndStripsEnableSearch() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);

        String openAiResponse = "{\"id\":\"cmpl-1\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"测试成功\"}}]}";
        String sseBody = "data:{\"response\":{\"result_code\":\"OK\",\"result_msg\":\"Success\",\"message\":"
            + jsonQuote(openAiResponse) + "}}\n\n";

        server.expect(requestTo(TEST_GATEWAY_URL))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Accept", MediaType.TEXT_EVENT_STREAM_VALUE))
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("productInstanceId=intellidoctor-skmedisaas-prod")))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("enable_search"))))
            .andRespond(withSuccess(sseBody, MediaType.TEXT_EVENT_STREAM));

        AntDigitalLlmClient client = new AntDigitalLlmClient(objectMapper, permissiveSecurityService(), restTemplate);
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("model", "DTMedicus-LLM");
        payload.put("enable_search", true);
        payload.put("messages", Collections.singletonList(Collections.singletonMap("role", "user")));

        ChatOnceResult result = client.chatOnce(sampleConfig(true), payload, "ai-chat");

        assertEquals("测试成功", result.getContent());
        assertNotNull(result.getCompletionNode());
        server.verify();
    }

    @Test
    void chatStreamUnwrapsDoubleDataSseEnvelopes() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);

        String frame1 = "data:{\"response\":{\"result_code\":\"OK\",\"message\":"
            + jsonQuote("data: {\"choices\":[{\"delta\":{\"content\":\"低盐\"}}]}") + "}}\n";
        String frame2 = "data:{\"response\":{\"result_code\":\"OK\",\"message\":"
            + jsonQuote("data: {\"choices\":[{\"delta\":{\"content\":\"饮食\"}}]}") + "}}\n";
        String frame3 = "data:{\"response\":{\"result_code\":\"OK\",\"message\":\"data: [DONE]\"}}\n\n";

        server.expect(requestTo(TEST_GATEWAY_URL))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess(frame1 + frame2 + frame3, MediaType.TEXT_EVENT_STREAM));

        AntDigitalLlmClient client = new AntDigitalLlmClient(objectMapper, permissiveSecurityService(), restTemplate);
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("model", "DTMedicus-LLM");
        payload.put("messages", Collections.singletonList(Collections.singletonMap("role", "user")));

        List<String> forwarded = new ArrayList<String>();
        client.chatStream(sampleConfig(true), payload, "ai-chat-stream", forwarded::add);

        assertEquals(3, forwarded.size());
        assertTrue(forwarded.get(0).contains("低盐"));
        assertTrue(forwarded.get(1).contains("饮食"));
        assertEquals("data: [DONE]", forwarded.get(2));
        server.verify();
    }

    @Test
    void gatewayEntityErrorIsMappedToSanitizedBusinessExceptionWithoutLeakingInternalIp() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);

        String entityJson = "{\"response\":{\"result_code\":\"API_UNAVAILABLE\",\"result_msg\":\"when execute http request to url:http://47.103.137.200/api/v1/gw/chat/completions\"}}";
        String sseBody = "data:{\"entity\":" + jsonQuote(entityJson) + "}\n\n";

        server.expect(requestTo(TEST_GATEWAY_URL))
            .andRespond(withSuccess(sseBody, MediaType.TEXT_EVENT_STREAM));

        AntDigitalLlmClient client = new AntDigitalLlmClient(objectMapper, permissiveSecurityService(), restTemplate);
        BusinessException ex = assertThrows(BusinessException.class,
            () -> client.chatOnce(sampleConfig(true), Collections.singletonMap("model", "DTMedicus-LLM"), "ai-chat"));

        assertTrue(ex.getMessage().contains("API_UNAVAILABLE"));
        assertFalse(ex.getMessage().contains("47.103.137.200"));
        server.verify();
    }

    @Test
    void validateConfigRejectsMissingRequiredFields() {
        AntDigitalLlmClient client = new AntDigitalLlmClient(objectMapper, permissiveSecurityService(), new RestTemplate());
        AntDigitalRequestConfig missingCustomCode = new AntDigitalRequestConfig(
            TEST_GATEWAY_URL, "ak", "sk", "", "inst", "SKINTELLIDOCTOR", true);

        BusinessException ex = assertThrows(BusinessException.class, () -> client.validateConfig(missingCustomCode));
        assertTrue(ex.getMessage().contains("custom_code"));
    }

    private OutboundSecurityService permissiveSecurityService() {
        OutboundSecurityProperties properties = new OutboundSecurityProperties();
        properties.setAllowAllHosts(true);
        properties.setAllowPrivateNetwork(true);
        properties.setAllowInsecureHttp(true);
        return new OutboundSecurityService(properties);
    }

    private AntDigitalRequestConfig sampleConfig(boolean camel) {
        return new AntDigitalRequestConfig(
            TEST_GATEWAY_URL,
            "access-key",
            "secret-key",
            "BXLYFNGB",
            AntDigitalLlmClient.DEFAULT_PRODUCT_INSTANCE_ID,
            AntDigitalLlmClient.DEFAULT_PROD_CODE,
            camel
        );
    }

    private String jsonQuote(String raw) {
        try {
            return objectMapper.writeValueAsString(raw);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
