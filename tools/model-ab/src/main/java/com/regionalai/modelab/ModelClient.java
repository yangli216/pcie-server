package com.regionalai.modelab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;

class ModelClient {
    static final String DT_MODEL = "DTMedicus-LLM";
    private final URL endpoint;
    final String model;
    private final String bearer;
    private final GatewayForm gateway;
    final Boolean enableThinking;

    ModelClient(URL endpoint, String model, String bearer, GatewayForm gateway) {
        this(endpoint, model, bearer, gateway, null);
    }

    ModelClient(URL endpoint, String model, String bearer, GatewayForm gateway, Boolean enableThinking) {
        this.endpoint = endpoint;
        this.model = model;
        this.bearer = bearer;
        this.gateway = gateway;
        this.enableThinking = enableThinking;
    }

    String run(Sample sample, boolean stream, String requestId, TextSink sink) throws IOException {
        ObjectNode body = sample.payload(model, stream);
        if (enableThinking != null) body.put("enable_thinking", enableThinking);
        return runPayload(body, requestId, sink, null, null, 15_000, 185_000);
    }

    String runPayload(ObjectNode body, String requestId, TextSink sink, Map<String, String> gatewayFields,
                      ObjectNode diagnostics, int connectMillis, int readMillis) throws IOException {
        boolean stream = body.path("stream").booleanValue();
        String payload = ModelAb.JSON.writeValueAsString(body);
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(connectMillis);
            connection.setReadTimeout(readMillis);
            connection.setDoOutput(true);
            boolean outerSse = gateway != null || stream;
            connection.setRequestProperty("Accept", outerSse ? "text/event-stream" : "application/json");
            if (gateway == null) {
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                if (!bearer.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + bearer);
            } else {
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                payload = gatewayFields == null ? gateway.encode(payload, requestId, Instant.now()) : gateway.encode(payload, gatewayFields);
            }
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream request = connection.getOutputStream()) {
                request.write(bytes);
            }
            int status = connection.getResponseCode();
            if (diagnostics != null) diagnostics.put("httpStatus", status);
            if (status < 200 || status >= 300) {
                throw new ProtocolError("HTTP " + status + " · 上游拒绝请求");
            }
            if (outerSse && !isEventStream(connection.getContentType())) {
                throw new ProtocolError("上游响应类型与 SSE 协议不符");
            }
            try (InputStream response = new LimitedInput(connection.getInputStream(), 4 * 1024 * 1024)) {
                if (outerSse) {
                    return readEvents(response, stream, gateway == null ? null : requestId, sink, diagnostics);
                }
                return completion(ModelAb.JSON.readTree(response), sink);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static boolean isEventStream(String type) {
        return type != null && "text/event-stream".equals(type.split(";", 2)[0].trim().toLowerCase(Locale.ROOT));
    }

    private String readEvents(InputStream response, boolean stream, String requestId, TextSink sink, ObjectNode diagnostics) throws IOException {
        EventReader events = new EventReader(response);
        String finish = "";
        String data;
        while ((data = events.next()) != null) {
            if (requestId != null) {
                data = unwrap(data, requestId, diagnostics);
                if (data.trim().isEmpty()) continue;
                if (!stream) return completion(ModelAb.JSON.readTree(data), sink);
                if (!data.startsWith("data:")) throw new ProtocolError("网关增量缺少内层 data 字段");
                data = data.substring(5);
            }
            data = data.trim();
            if (data.isEmpty()) continue;
            if ("[DONE]".equals(data)) return finish;
            JsonNode root = ModelAb.JSON.readTree(data);
            JsonNode choice = firstChoice(root);
            JsonNode content = choice.path("delta").path("content");
            if (content.isTextual()) sink.accept(content.textValue());
            String frameFinish = safeFinish(choice.path("finish_reason").asText(""));
            if (!frameFinish.isEmpty()) finish = frameFinish;
        }
        throw new ProtocolError(stream ? "上游连接提前结束，缺少 [DONE] 结束帧" : "网关未返回非流式结果");
    }

    private static String completion(JsonNode root, TextSink sink) throws IOException {
        JsonNode choice = firstChoice(root);
        JsonNode content = choice.path("message").path("content");
        if (!content.isTextual()) throw new ProtocolError("模型响应缺少 choices[0].message.content");
        sink.accept(content.textValue());
        return safeFinish(choice.path("finish_reason").asText(""));
    }

    private static JsonNode firstChoice(JsonNode root) throws ProtocolError {
        if (root == null || !root.isObject()) throw new ProtocolError("模型响应不是 JSON 对象");
        if (root.hasNonNull("error")) throw new ProtocolError("模型返回错误帧");
        if (!root.path("choices").isArray()) throw new ProtocolError("模型响应缺少 choices 数组");
        return root.path("choices").path(0);
    }

    private String unwrap(String data, String requestId, ObjectNode diagnostics) throws IOException {
        JsonNode envelope = ModelAb.JSON.readTree(data);
        if (envelope == null || !envelope.isObject()) throw new ProtocolError("网关信封格式异常");
        JsonNode response = envelope.path("response");
        if (response.isMissingNode() && envelope.path("entity").isTextual()) {
            JsonNode entity = ModelAb.JSON.readTree(envelope.path("entity").textValue());
            if (entity != null && entity.isObject()) response = entity.has("response") ? entity.path("response") : entity;
        }
        if (response.isMissingNode()) response = envelope;
        if (!response.isObject()) throw new ProtocolError("网关信封格式异常");
        JsonNode receivedId = response.path("req_msg_id");
        if (!receivedId.isMissingNode() && !requestId.equals(receivedId.asText())) {
            throw new ProtocolError("网关回包请求 ID 不匹配");
        }
        String code = response.path("result_code").asText();
        if (diagnostics != null && !code.isEmpty()) {
            String safeCode = code.matches("[A-Za-z][A-Za-z0-9_]{0,63}") ? gateway.redact(code) : "UNKNOWN";
            diagnostics.put("resultCode", safeCode);
        }
        switch (code) {
            case "OK":
                JsonNode message = response.path("message");
                if (message.isTextual()) return message.textValue();
                if (message.isMissingNode() || message.isNull()) return "";
                throw new ProtocolError("网关 message 字段格式异常");
            case "Unauthorized": throw new ProtocolError("Unauthorized · 网关签名未通过");
            case "UNAUTHORIZED": throw new ProtocolError("UNAUTHORIZED · 租户未开通或无权限");
            case "PARAM_ERROR": throw new ProtocolError("PARAM_ERROR · 网关参数校验失败");
            case "API_KEY_INVALID": throw new ProtocolError("API_KEY_INVALID · 上游模型凭据无效");
            case "QPS_STOPPED": throw new ProtocolError("QPS_STOPPED · 账户服务已关停");
            case "SYSTEM_ERROR": throw new ProtocolError("SYSTEM_ERROR · 网关或模型暂不可用");
            case "API_UNAVAILABLE": throw new ProtocolError("API_UNAVAILABLE · 网关接口不可用");
            case "": throw new ProtocolError("网关信封缺少 result_code");
            default: throw new ProtocolError("网关返回未识别的业务错误");
        }
    }

    private static String safeFinish(String value) {
        switch (value) {
            case "stop":
            case "length":
            case "content_filter":
            case "tool_calls":
            case "function_call":
                return value;
            default:
                return value.isEmpty() ? "" : "other";
        }
    }

    interface TextSink {
        void accept(String text) throws IOException;
    }

    static final class ProtocolError extends IOException {
        ProtocolError(String message) {
            super(message);
        }
    }

    static final class LimitedInput extends FilterInputStream {
        private int remaining;

        LimitedInput(InputStream input, int limit) {
            super(input);
            this.remaining = limit;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value != -1) consume(1);
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = super.read(bytes, offset, Math.min(length, remaining + 1));
            if (count > 0) consume(count);
            return count;
        }

        private void consume(int count) throws ProtocolError {
            remaining -= count;
            if (remaining < 0) throw new ProtocolError("响应超过允许大小");
        }
    }

    private static final class EventReader {
        private final BufferedReader reader;

        EventReader(InputStream input) {
            reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        }

        String next() throws IOException {
            StringBuilder data = new StringBuilder();
            boolean hasData = false;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() && hasData) return data.toString();
                if ("data".equals(line) || line.startsWith("data:")) {
                    if (hasData) data.append('\n');
                    String value = line.length() > 4 ? line.substring(5) : "";
                    data.append(value.startsWith(" ") ? value.substring(1) : value);
                    hasData = true;
                }
            }
            return null;
        }
    }
}
