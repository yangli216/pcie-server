package com.regionalai.floatingball.server.modules.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService.OutboundCall;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

@Component
public class AntDigitalLlmClient {

    public static final String PROVIDER_ID = "antdigital-llm";
    public static final String DEFAULT_GATEWAY_URL = "https://stream-openapi.antdigital.com/gateway-stream.do";
    public static final String DEFAULT_MODEL = "DTMedicus-LLM";
    public static final String DEFAULT_PROD_CODE = "SKINTELLIDOCTOR";
    public static final String DEFAULT_PRODUCT_INSTANCE_ID = "intellidoctor-skmedisaas-prod";
    public static final String METHOD_LLM_SSE_QUERY = "antdigital.intellidoctor.llm.sse.query";

    private static final Logger log = LoggerFactory.getLogger(AntDigitalLlmClient.class);
    private static final int MIN_READ_TIMEOUT_MS = 180_000;
    private static final String BASE_SDK_VERSION = "TeaSDK-2.0";
    private static final String API_VERSION = "1.0";
    private static final String SIGN_TYPE = "HmacSHA1";
    private static final DateTimeFormatter UTC_FORMATTER =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private final ObjectMapper objectMapper;
    private final OutboundSecurityService outboundSecurityService;
    private final RestTemplate restTemplate;

    @Autowired
    public AntDigitalLlmClient(ObjectMapper objectMapper,
                               OutboundSecurityService outboundSecurityService,
                               @Value("${floating-ball.ai.connect-timeout-ms:30000}") int connectTimeoutMs,
                               @Value("${floating-ball.ai.read-timeout-ms:120000}") int readTimeoutMs) {
        this(objectMapper, outboundSecurityService, buildRestTemplate(connectTimeoutMs, readTimeoutMs));
    }

    AntDigitalLlmClient(ObjectMapper objectMapper,
                        OutboundSecurityService outboundSecurityService,
                        RestTemplate restTemplate) {
        this.objectMapper = objectMapper;
        this.outboundSecurityService = outboundSecurityService;
        this.restTemplate = restTemplate;
    }

    private static RestTemplate buildRestTemplate(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.max(1000, connectTimeoutMs));
        factory.setReadTimeout(Math.max(MIN_READ_TIMEOUT_MS, readTimeoutMs));
        return new RestTemplate(factory);
    }

    public static boolean isAntDigitalProvider(String provider) {
        return StringUtils.hasText(provider) && PROVIDER_ID.equalsIgnoreCase(provider.trim());
    }

    public void validateConfig(AntDigitalRequestConfig config) {
        if (config == null) {
            throw new BusinessException("未配置蚂蚁数科大模型参数");
        }
        if (!StringUtils.hasText(config.getGatewayUrl())) {
            throw new BusinessException("未配置蚂蚁数科流式网关地址");
        }
        if (!StringUtils.hasText(config.getAccessKey())) {
            throw new BusinessException("未配置蚂蚁数科 Access Key (AK)");
        }
        if (!StringUtils.hasText(config.getSecretKey())) {
            throw new BusinessException("未配置蚂蚁数科 Secret Key (SK)");
        }
        if (!StringUtils.hasText(config.getCustomCode())) {
            throw new BusinessException("未配置蚂蚁数科租户编码 (custom_code)");
        }
        if (!StringUtils.hasText(config.getProductInstanceId())) {
            throw new BusinessException("未配置蚂蚁数科产品实例 ID");
        }
    }

    public void validateGatewayUrl(AntDigitalRequestConfig config, String scene) {
        validateConfig(config);
        outboundSecurityService.validateHttpUrl(config.getGatewayUrl().trim(), scene);
    }

    public ChatOnceResult chatOnce(AntDigitalRequestConfig config,
                                   Map<String, Object> openAiPayload,
                                   String scene) {
        validateConfig(config);
        Map<String, Object> sanitizedPayload = sanitizeOpenAiPayload(openAiPayload, Boolean.FALSE);
        String reqMsgId = newNonce();
        String formBody = encodeFormBody(buildSignedFormParams(config, sanitizedPayload, reqMsgId, utcTimestamp()));

        OutboundCall outboundCall = null;
        try {
            outboundCall = outboundSecurityService.acquireHttp(config.getGatewayUrl().trim(), scene);
            final OutboundCall activeCall = outboundCall;
            ChatOnceResult result = restTemplate.execute(
                activeCall.getUrl(),
                HttpMethod.POST,
                requestCallback -> {
                    requestCallback.getHeaders().setContentType(MediaType.APPLICATION_FORM_URLENCODED);
                    requestCallback.getHeaders().setAccept(Collections.singletonList(MediaType.TEXT_EVENT_STREAM));
                    requestCallback.getBody().write(formBody.getBytes(StandardCharsets.UTF_8));
                },
                response -> parseOnceResponse(response.getBody())
            );
            if (result == null || (!StringUtils.hasText(result.getContent()) && result.getCompletionNode() == null)) {
                throw new BusinessException("蚂蚁数科大模型响应为空");
            }
            activeCall.success();
            return result;
        } catch (HttpStatusCodeException ex) {
            markOutboundFailure(outboundCall, ex);
            log.warn("antdigital llm http error. scene={}, status={}, reqMsgId={}", scene, ex.getRawStatusCode(), reqMsgId);
            throw new BusinessException("蚂蚁数科大模型调用失败（HTTP " + ex.getRawStatusCode() + "）");
        } catch (ResourceAccessException ex) {
            markOutboundFailure(outboundCall, ex);
            log.warn("antdigital llm network error. scene={}, reqMsgId={}, error={}", scene, reqMsgId, ex.getMessage());
            throw new BusinessException("蚂蚁数科大模型服务不可达或超时，请稍后重试");
        } catch (BusinessException ex) {
            markOutboundFailure(outboundCall, ex);
            throw ex;
        } catch (RuntimeException ex) {
            markOutboundFailure(outboundCall, ex);
            log.warn("antdigital llm unexpected error. scene={}, reqMsgId={}, error={}", scene, reqMsgId, ex.getMessage());
            throw new BusinessException("蚂蚁数科大模型调用异常，请稍后重试");
        }
    }

    public void chatStream(AntDigitalRequestConfig config,
                           Map<String, Object> openAiPayload,
                           String scene,
                           Consumer<String> openAiSseLineConsumer) {
        validateConfig(config);
        Map<String, Object> sanitizedPayload = sanitizeOpenAiPayload(openAiPayload, Boolean.TRUE);
        String reqMsgId = newNonce();
        String formBody = encodeFormBody(buildSignedFormParams(config, sanitizedPayload, reqMsgId, utcTimestamp()));

        OutboundCall outboundCall = null;
        try {
            outboundCall = outboundSecurityService.acquireHttp(config.getGatewayUrl().trim(), scene);
            final OutboundCall activeCall = outboundCall;
            restTemplate.execute(
                activeCall.getUrl(),
                HttpMethod.POST,
                requestCallback -> {
                    requestCallback.getHeaders().setContentType(MediaType.APPLICATION_FORM_URLENCODED);
                    requestCallback.getHeaders().setAccept(Collections.singletonList(MediaType.TEXT_EVENT_STREAM));
                    requestCallback.getBody().write(formBody.getBytes(StandardCharsets.UTF_8));
                },
                response -> {
                    streamEnvelopeBody(response.getBody(), openAiSseLineConsumer);
                    return null;
                }
            );
            activeCall.success();
        } catch (HttpStatusCodeException ex) {
            markOutboundFailure(outboundCall, ex);
            log.warn("antdigital llm stream http error. scene={}, status={}, reqMsgId={}", scene, ex.getRawStatusCode(), reqMsgId);
            throw new BusinessException("蚂蚁数科大模型流式调用失败（HTTP " + ex.getRawStatusCode() + "）");
        } catch (ResourceAccessException ex) {
            markOutboundFailure(outboundCall, ex);
            log.warn("antdigital llm stream network error. scene={}, reqMsgId={}, error={}", scene, reqMsgId, ex.getMessage());
            throw new BusinessException("蚂蚁数科大模型流式服务不可达或超时，请稍后重试");
        } catch (BusinessException ex) {
            markOutboundFailure(outboundCall, ex);
            throw ex;
        } catch (RuntimeException ex) {
            markOutboundFailure(outboundCall, ex);
            log.warn("antdigital llm stream unexpected error. scene={}, reqMsgId={}, error={}", scene, reqMsgId, ex.getMessage());
            throw new BusinessException("蚂蚁数科大模型流式调用异常，请稍后重试");
        }
    }

    Map<String, String> buildSignedFormParams(AntDigitalRequestConfig config,
                                              Map<String, Object> openAiPayload,
                                              String reqMsgId,
                                              String reqTime) {
        String requestBodyJson;
        try {
            requestBodyJson = objectMapper.writeValueAsString(openAiPayload);
        } catch (Exception ex) {
            throw new BusinessException("序列化蚂蚁数科请求体失败");
        }

        Map<String, String> params = new TreeMap<String, String>();
        params.put("base_sdk_version", BASE_SDK_VERSION);
        params.put("_prod_code", StringUtils.hasText(config.getProdCode()) ? config.getProdCode().trim() : DEFAULT_PROD_CODE);
        params.put("req_msg_id", reqMsgId);
        params.put("method", METHOD_LLM_SSE_QUERY);
        params.put("version", API_VERSION);
        params.put("access_key", config.getAccessKey().trim());
        params.put("sign_type", SIGN_TYPE);
        params.put("req_time", reqTime);
        String instanceKey = config.isProductInstanceCamel() ? "productInstanceId" : "product_instance_id";
        params.put(instanceKey, config.getProductInstanceId().trim());
        params.put("custom_code", config.getCustomCode().trim());
        params.put("trace_id", reqMsgId);
        params.put("request_body", requestBodyJson);

        String sign = computeSignature(params, config.getSecretKey().trim());
        Map<String, String> signed = new LinkedHashMap<String, String>(params);
        signed.put("sign", sign);
        return signed;
    }

    public static String computeSignature(Map<String, String> params, String secretKey) {
        TreeMap<String, String> sorted = new TreeMap<String, String>();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (StringUtils.hasText(entry.getKey()) && StringUtils.hasText(entry.getValue()) && !"sign".equals(entry.getKey())) {
                sorted.put(entry.getKey(), entry.getValue());
            }
        }
        StringBuilder canonical = new StringBuilder();
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (canonical.length() > 0) {
                canonical.append('&');
            }
            canonical.append(percentEncode(entry.getKey()))
                .append('=')
                .append(percentEncode(entry.getValue()));
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secretKey.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            byte[] rawHmac = mac.doFinal(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(rawHmac);
        } catch (Exception ex) {
            throw new BusinessException("蚂蚁数科请求签名失败");
        }
    }

    static String percentEncode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name())
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
        } catch (UnsupportedEncodingException ex) {
            throw new IllegalStateException("UTF-8 not supported", ex);
        }
    }

    private String encodeFormBody(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (!StringUtils.hasText(entry.getValue())) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('&');
            }
            try {
                sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8.name()))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8.name()));
            } catch (UnsupportedEncodingException ex) {
                throw new IllegalStateException("UTF-8 not supported", ex);
            }
        }
        return sb.toString();
    }

    private Map<String, Object> sanitizeOpenAiPayload(Map<String, Object> source, Boolean streamFlag) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        if (source != null) {
            payload.putAll(source);
        }
        // 蚂蚁数科 OpenAI 协议未声明支持 DashScope 专属 enable_search 字段，移除避免网关参数拒绝
        payload.remove("enable_search");
        payload.put("stream", streamFlag);
        return payload;
    }

    private ChatOnceResult parseOnceResponse(InputStream inputStream) throws IOException {
        StringBuilder rawBuilder = new StringBuilder();
        StringBuilder streamedTextBuilder = new StringBuilder();
        JsonNode completionNode = null;

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                rawBuilder.append(line).append('\n');
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("event:") || trimmed.startsWith("id:") || trimmed.startsWith(":")) {
                    continue;
                }
                String dataLine = trimmed.startsWith("data:") ? trimmed.substring(5).trim() : trimmed;
                if (dataLine.isEmpty() || "[DONE]".equals(dataLine)) {
                    continue;
                }
                String message = extractEnvelopeMessage(dataLine);
                if (!StringUtils.hasText(message)) {
                    continue;
                }
                String trimmedMsg = message.trim();
                if (trimmedMsg.startsWith("data:")) {
                    // 容错：若上游返回了流式分帧，聚合 delta.content
                    String[] subLines = trimmedMsg.split("\\r?\\n");
                    for (String subLine : subLines) {
                        String s = subLine.trim();
                        if (!s.startsWith("data:")) {
                            continue;
                        }
                        String payload = s.substring(5).trim();
                        if (payload.isEmpty() || "[DONE]".equals(payload)) {
                            continue;
                        }
                        try {
                            JsonNode chunk = objectMapper.readTree(payload);
                            String delta = extractDeltaOrMessageContent(chunk);
                            if (delta != null) {
                                streamedTextBuilder.append(delta);
                            }
                        } catch (Exception ignore) {
                            log.debug("antdigital llm ignore unparseable sse chunk");
                        }
                    }
                } else {
                    try {
                        completionNode = objectMapper.readTree(trimmedMsg);
                    } catch (Exception ex) {
                        log.warn("antdigital llm non-stream message parse failed: {}", ex.getMessage());
                    }
                }
            }
        }

        String content = null;
        if (completionNode != null) {
            content = extractDeltaOrMessageContent(completionNode);
        }
        if (!StringUtils.hasText(content) && streamedTextBuilder.length() > 0) {
            content = streamedTextBuilder.toString();
        }
        return new ChatOnceResult(content, completionNode, rawBuilder.toString());
    }

    private void streamEnvelopeBody(InputStream inputStream, Consumer<String> openAiSseLineConsumer) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("event:") || trimmed.startsWith("id:") || trimmed.startsWith(":")) {
                    continue;
                }
                String dataLine = trimmed.startsWith("data:") ? trimmed.substring(5).trim() : trimmed;
                if (dataLine.isEmpty() || "[DONE]".equals(dataLine)) {
                    continue;
                }
                String message = extractEnvelopeMessage(dataLine);
                if (!StringUtils.hasText(message)) {
                    continue;
                }
                String trimmedMsg = message.trim();
                if (trimmedMsg.startsWith("data:")) {
                    String[] subLines = trimmedMsg.split("\\r?\\n");
                    for (String subLine : subLines) {
                        String s = subLine.trim();
                        if (s.startsWith("data:")) {
                            openAiSseLineConsumer.accept(s);
                        }
                    }
                } else {
                    // 容错：若上游返回了非流式完整 OpenAI JSON，也包装为 data: 行交由消费者处理
                    openAiSseLineConsumer.accept("data: " + trimmedMsg);
                }
            }
        }
    }

    String extractEnvelopeMessage(String envelopeJson) {
        JsonNode envelope;
        try {
            envelope = objectMapper.readTree(envelopeJson);
        } catch (Exception ex) {
            log.debug("antdigital llm non-json frame ignored");
            return null;
        }
        if (envelope == null || !envelope.isObject()) {
            return null;
        }
        String topCode = envelope.path("code").asText("");
        if (StringUtils.hasText(topCode) && !"OK".equalsIgnoreCase(topCode)) {
            throw buildGatewayError(topCode, envelope.path("message").asText(""));
        }

        JsonNode resp = envelope.path("response");
        if ((resp.isMissingNode() || resp.isNull()) && envelope.has("entity") && envelope.get("entity").isTextual()) {
            try {
                JsonNode entityNode = objectMapper.readTree(envelope.get("entity").asText());
                if (entityNode != null && entityNode.isObject()) {
                    JsonNode entityResp = entityNode.path("response");
                    resp = (entityResp.isMissingNode() || entityResp.isNull()) ? entityNode : entityResp;
                }
            } catch (Exception ignore) {
                log.debug("antdigital llm entity is not json");
            }
        }
        if (resp == null || resp.isMissingNode() || resp.isNull()) {
            resp = envelope;
        }

        String resultCode = resp.path("result_code").asText("");
        if (StringUtils.hasText(resultCode) && !"OK".equalsIgnoreCase(resultCode)) {
            throw buildGatewayError(resultCode, resp.path("result_msg").asText(""));
        }
        JsonNode messageNode = resp.get("message");
        if (messageNode == null || messageNode.isNull()) {
            return null;
        }
        return messageNode.isTextual() ? messageNode.asText() : messageNode.toString();
    }

    private BusinessException buildGatewayError(String resultCode, String resultMsg) {
        log.warn("antdigital llm gateway rejected. resultCode={}, resultMsg={}", resultCode, resultMsg);
        if ("Unauthorized".equals(resultCode)) {
            return new BusinessException("蚂蚁数科网关签名校验失败（Unauthorized），请核对 AK/SK 配置");
        }
        if ("UNAUTHORIZED".equals(resultCode)) {
            return new BusinessException("蚂蚁数科租户未开通服务（UNAUTHORIZED），请核对 custom_code");
        }
        if ("PARAM_ERROR".equalsIgnoreCase(resultCode)) {
            return new BusinessException("蚂蚁数科参数错误（PARAM_ERROR），请核对模型名称与请求配置");
        }
        if ("API_KEY_INVALID".equalsIgnoreCase(resultCode)) {
            return new BusinessException("蚂蚁数科模型服务密钥无效（API_KEY_INVALID）");
        }
        if ("QPS_STOPPED".equalsIgnoreCase(resultCode)) {
            return new BusinessException("蚂蚁数科账户服务已关停（QPS_STOPPED）");
        }
        if ("API_UNAVAILABLE".equalsIgnoreCase(resultCode) || "SYSTEM_ERROR".equalsIgnoreCase(resultCode)) {
            return new BusinessException("蚂蚁数科大模型服务暂时不可用（" + resultCode + "），请稍后重试");
        }
        return new BusinessException("蚂蚁数科大模型返回错误（" + resultCode + "）");
    }

    private String extractDeltaOrMessageContent(JsonNode node) {
        if (node == null) {
            return null;
        }
        JsonNode choices = node.path("choices");
        if (!choices.isArray() || choices.size() == 0) {
            return null;
        }
        JsonNode first = choices.get(0);
        JsonNode messageContent = first.path("message").path("content");
        if (messageContent.isTextual()) {
            return messageContent.asText();
        }
        JsonNode deltaContent = first.path("delta").path("content");
        if (deltaContent.isTextual()) {
            return deltaContent.asText();
        }
        return null;
    }

    private void markOutboundFailure(OutboundCall outboundCall, Exception ex) {
        if (outboundCall != null) {
            outboundCall.failure(ex);
        }
    }

    private String newNonce() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private String utcTimestamp() {
        return UTC_FORMATTER.format(Instant.now());
    }

    public static final class AntDigitalRequestConfig {

        private final String gatewayUrl;
        private final String accessKey;
        private final String secretKey;
        private final String customCode;
        private final String productInstanceId;
        private final String prodCode;
        private final boolean productInstanceCamel;

        public AntDigitalRequestConfig(String gatewayUrl,
                                       String accessKey,
                                       String secretKey,
                                       String customCode,
                                       String productInstanceId,
                                       String prodCode,
                                       boolean productInstanceCamel) {
            this.gatewayUrl = gatewayUrl;
            this.accessKey = accessKey;
            this.secretKey = secretKey;
            this.customCode = customCode;
            this.productInstanceId = productInstanceId;
            this.prodCode = prodCode;
            this.productInstanceCamel = productInstanceCamel;
        }

        public String getGatewayUrl() {
            return gatewayUrl;
        }

        public String getAccessKey() {
            return accessKey;
        }

        public String getSecretKey() {
            return secretKey;
        }

        public String getCustomCode() {
            return customCode;
        }

        public String getProductInstanceId() {
            return productInstanceId;
        }

        public String getProdCode() {
            return prodCode;
        }

        public boolean isProductInstanceCamel() {
            return productInstanceCamel;
        }
    }

    public static final class ChatOnceResult {

        private final String content;
        private final JsonNode completionNode;
        private final String rawBody;

        public ChatOnceResult(String content, JsonNode completionNode, String rawBody) {
            this.content = content;
            this.completionNode = completionNode;
            this.rawBody = rawBody;
        }

        public String getContent() {
            return content;
        }

        public JsonNode getCompletionNode() {
            return completionNode;
        }

        public String getRawBody() {
            return rawBody;
        }
    }
}
