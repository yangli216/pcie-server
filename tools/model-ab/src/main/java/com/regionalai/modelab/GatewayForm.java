package com.regionalai.modelab;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.StringJoiner;

final class GatewayForm {
    private final String ak;
    private final String sk;
    private final String customCode;
    private final boolean epochMillis;
    private final Map<String, String> routing;
    private final String traceId;

    GatewayForm(String ak, String sk, String customCode, String productInstanceId, boolean epochMillis) {
        this(ak, sk, customCode, productInstanceId, epochMillis, "antdigital.intellidoctor.llm.sse.query",
            "1.0", "SKINTELLIDOCTOR", "TeaSDK-2.0", "");
    }

    GatewayForm(String ak, String sk, String customCode, String productInstanceId, boolean epochMillis,
                String method, String version, String productCode, String sdkVersion, String traceId) {
        this.ak = ak;
        this.sk = sk;
        this.customCode = customCode;
        this.epochMillis = epochMillis;
        this.traceId = traceId;
        routing = new LinkedHashMap<>();
        routing.put("_prod_code", productCode);
        routing.put("method", method);
        routing.put("version", version);
        routing.put("productInstanceId", productInstanceId);
        if (!sdkVersion.isEmpty()) routing.put("base_sdk_version", sdkVersion);
    }

    Map<String, String> requestFields(String requestId, Instant now) {
        Map<String, String> fields = new LinkedHashMap<>(routing);
        fields.put("req_msg_id", requestId);
        fields.put("req_time", epochMillis ? String.valueOf(now.toEpochMilli()) : now.truncatedTo(ChronoUnit.SECONDS).toString());
        fields.put("sign_type", "HmacSHA1");
        if (!customCode.isEmpty()) fields.put("custom_code", customCode);
        fields.put("trace_id", traceId.isEmpty() ? requestId : traceId);
        return fields;
    }

    String encode(String body, String requestId, Instant now) {
        return encode(body, requestFields(requestId, now));
    }

    String encode(String body, Map<String, String> requestFields) {
        Map<String, String> fields = new LinkedHashMap<>(requestFields);
        fields.put("access_key", ak);
        fields.put("request_body", body);
        fields.put("sign", sign(fields, sk));
        return encodeFields(fields);
    }

    String redact(String value) {
        return value.replace(ak, "[已隐藏]").replace(sk, "[已隐藏]");
    }

    // Canonical encoding and HMAC match AntchainUtils.getSignature in antchain-util 0.1.9.
    static String sign(Map<String, String> fields, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            byte[] digest = mac.doFinal(encodeFields(new TreeMap<>(fields)).getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("网关签名初始化失败");
        }
    }

    private static String encodeFields(Map<String, String> fields) {
        StringJoiner encoded = new StringJoiner("&");
        fields.forEach((key, value) -> encoded.add(encodeValue(key) + "=" + encodeValue(value)));
        return encoded.toString();
    }

    private static String encodeValue(String text) {
        try {
            return URLEncoder.encode(text, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
