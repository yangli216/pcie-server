package com.regionalai.modelab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URL;
import java.time.Instant;
import java.util.Map;

final class GatewayProbe {
    private final GatewayForm form;
    private final ObjectNode payload;
    private final int connectSeconds;
    private final int readSeconds;
    private final String timeFormat;
    final Sample sample;
    final ObjectNode diagnostics = ModelAb.JSON.createObjectNode();

    GatewayProbe(JsonNode request, Sample sample) {
        this.sample = sample;
        JsonNode gateway = request.path("gateway");
        JsonNode options = request.path("options");
        timeFormat = text(gateway, "timeFormat", 16, true);
        if (!"sdk-utc".equals(timeFormat) && !"epoch-ms".equals(timeFormat)) {
            throw new IllegalArgumentException("请选择有效的 req_time 格式");
        }
        form = new GatewayForm(text(gateway, "ak", 512, true), text(gateway, "sk", 512, true),
            text(gateway, "custom_code", 128, false), text(gateway, "productInstanceId", 128, true),
            "epoch-ms".equals(timeFormat), text(gateway, "method", 128, true), text(gateway, "version", 32, true),
            text(gateway, "_prod_code", 64, true), text(gateway, "base_sdk_version", 64, false),
            text(gateway, "trace_id", 128, false));

        JsonNode messages = request.path("messages");
        if (!messages.isArray() || messages.isEmpty()) throw new IllegalArgumentException("messages 必须是非空数组");
        for (JsonNode message : messages) {
            String role = message.path("role").asText();
            if (!message.isObject() || message.size() != 2 || !message.path("content").isTextual()
                || !("system".equals(role) || "user".equals(role) || "assistant".equals(role))) {
                throw new IllegalArgumentException("messages 每项须包含受支持的 role 和文本 content");
            }
        }
        payload = ModelAb.JSON.createObjectNode().put("model", text(options, "model", 128, true))
            .put("stream", request.path("stream").booleanValue());
        payload.set("messages", messages);
        number(options, "temperature", 2);
        number(options, "top_p", 1);
        if (!options.path("max_tokens").isNull()) payload.put("max_tokens", integer(options, "max_tokens", Integer.MAX_VALUE));
        JsonNode thinking = options.path("enable_thinking");
        if (!thinking.isNull()) {
            if (!thinking.isBoolean()) throw new IllegalArgumentException("enable_thinking 必须为布尔值或省略");
            payload.put("enable_thinking", thinking.booleanValue());
        }
        connectSeconds = integer(options, "connectSeconds", 60);
        readSeconds = integer(options, "readSeconds", 300);
    }

    Sample jsonCheckSample() {
        return payload.path("messages").equals(sample.messages()) ? sample : null;
    }

    String run(URL endpoint, ModelClient demoClient, String requestId, ModelClient.TextSink sink) throws IOException {
        Map<String, String> fields = form.requestFields(requestId, Instant.now());
        diagnostics.put("endpoint", endpoint.toString()).put("httpMethod", "POST")
            .put("contentType", "application/x-www-form-urlencoded").put("accept", "text/event-stream")
            .put("timeFormat", timeFormat).put("connectSeconds", connectSeconds).put("readSeconds", readSeconds)
            .put("messageCount", payload.path("messages").size()).put("demo", demoClient != null);
        ObjectNode publicFields = diagnostics.putObject("gatewayFields");
        fields.forEach((key, value) -> publicFields.put(key, form.redact(value)));
        ObjectNode publicPayload = payload.deepCopy();
        publicPayload.remove("messages");
        publicPayload.put("model", form.redact(payload.path("model").asText()));
        diagnostics.set("modelOptions", publicPayload);

        if (demoClient != null) return demoClient.run(sample, payload.path("stream").booleanValue(), requestId, sink);
        ModelClient client = new ModelClient(endpoint, ModelClient.DT_MODEL, "", form);
        return client.runPayload(payload, requestId, sink, fields, diagnostics, connectSeconds * 1000, readSeconds * 1000);
    }

    private void number(JsonNode options, String field, double max) {
        JsonNode value = options.path(field);
        if (value.isNull()) return;
        if (!value.isNumber() || !Double.isFinite(value.doubleValue()) || value.doubleValue() < 0 || value.doubleValue() > max) {
            throw new IllegalArgumentException(field + " 超出允许范围");
        }
        payload.set(field, value);
    }

    private static int integer(JsonNode options, String field, int max) {
        JsonNode value = options.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 1 || value.intValue() > max) {
            throw new IllegalArgumentException(field + " 必须为有效的正整数");
        }
        return value.intValue();
    }

    private static String text(JsonNode object, String field, int limit, boolean required) {
        JsonNode value = object.path(field);
        if (!value.isTextual()) throw new IllegalArgumentException(field + " 必须为文本");
        String text = value.textValue().trim();
        if ((required && text.isEmpty()) || text.length() > limit || text.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(field + " 格式无效");
        }
        return text;
    }
}
