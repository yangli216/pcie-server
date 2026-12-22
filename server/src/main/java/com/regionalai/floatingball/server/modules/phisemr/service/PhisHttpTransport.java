package com.regionalai.floatingball.server.modules.phisemr.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.regionalai.floatingball.server.common.exception.ConflictException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpCookieJar;
import com.regionalai.floatingball.server.modules.auth.config.AdminAuthMode;
import com.regionalai.floatingball.server.modules.emrqc.config.EmrQcProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;

@Component
public final class PhisHttpTransport implements PhisEmrClient.Transport {
    private final ObjectMapper objectMapper;
    private final AdminAuthMode authMode;
    private final OutboundSecurityService outboundSecurityService;
    private final RestTemplate restTemplate;

    public PhisHttpTransport(ObjectMapper objectMapper, AdminAuthMode authMode,
                             OutboundSecurityService outboundSecurityService) {
        this(objectMapper, authMode, outboundSecurityService, new EmrQcProperties());
    }

    @Autowired
    public PhisHttpTransport(ObjectMapper objectMapper, AdminAuthMode authMode,
                             OutboundSecurityService outboundSecurityService, EmrQcProperties properties) {
        this.objectMapper = objectMapper;
        this.authMode = authMode;
        this.outboundSecurityService = outboundSecurityService;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.max(1000, properties.getConnectTimeoutMs()));
        factory.setReadTimeout(Math.max(1000, properties.getReadTimeoutMs()));
        this.restTemplate = new RestTemplate(factory);
    }

    @Override
    public JsonNode exchange(String serviceId, ArrayNode rpc, BbpCookieJar cookies) {
        authMode.requireBbp();
        if (cookies == null || !cookies.hasNonEmpty("tk")) {
            throw new ConflictException("EMR-PHIS-SESSION", "PHIS会话已失效，请重新登录后台");
        }
        // The /api gateway binds the RPC method in the URL and consumes its argument array.
        String method = rpc.path(0).asText();
        PhisEmrClient.requireReadMethod(serviceId, method);
        JsonNode body = rpc.path(1);
        if (rpc.size() != 2 || !body.isArray() || body.size() != 1 || !body.path(0).isObject()) {
            throw new IllegalArgumentException("PHIS 调用参数格式错误");
        }
        String url = authMode.normalizeBaseUrl() + "/api/" + serviceId + "/" + method;
        OutboundSecurityService.OutboundCall call = outboundSecurityService.acquireHttp(url, "EMR病历只读查询");
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));
        headers.setContentType(MediaType.APPLICATION_JSON);
        String cookieHeader = cookies.headerValue();
        if (StringUtils.hasText(cookieHeader)) {
            headers.set(HttpHeaders.COOKIE, cookieHeader);
        }
        try {
            // RestTemplate's entity converter logs request objects at DEBUG. Stream sensitive data directly.
            JsonNode data = restTemplate.execute(call.getUrl(), HttpMethod.POST, request -> {
                request.getHeaders().putAll(headers);
                objectMapper.writeValue(request.getBody(), body);
            }, response -> {
                if (!response.getStatusCode().is2xxSuccessful()) {
                    throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 服务返回非成功状态");
                }
                JsonNode payload = objectMapper.readTree(response.getBody());
                JsonNode result = PhisEmrClient.ADAPTER.equals(serviceId)
                    ? adapterResult(method, payload) : outpatientResult(payload);
                cookies.capture(response.getHeaders());
                return result;
            });
            call.success();
            return data;
        } catch (ServiceUnavailableException | ConflictException ex) {
            call.failure(new IllegalStateException("PHIS 请求未完成"));
            throw ex;
        } catch (HttpStatusCodeException ex) {
            call.failure(new IllegalStateException("PHIS 请求未完成"));
            int status = ex.getRawStatusCode();
            if (status == 401 || status == 403) {
                throw new ConflictException("EMR-PHIS-SESSION", "PHIS会话已失效，请重新登录后台");
            }
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 服务暂时不可用，请稍后重试");
        } catch (RestClientException ex) {
            call.failure(new IllegalStateException("PHIS 请求未完成"));
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 服务读取超时或网络异常，请稍后重试");
        } catch (Exception ex) {
            call.failure(new IllegalStateException("PHIS 请求未完成"));
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 服务返回内容不是有效 JSON");
        }
    }

    private JsonNode outpatientResult(JsonNode payload) {
        checkCode(payload);
        JsonNode body = payload.path("body");
        if (body.has("code")) checkCode(body);
        return requireData(body);
    }

    private JsonNode adapterResult(String method, JsonNode payload) {
        boolean visits = PhisEmrClient.VISITS.equals(method);
        if (payload == null || !payload.isObject()) throw invalidResponse();
        // QueryResult can be returned directly. Document methods always return a Result.
        if (visits && !payload.has("code") && payload.has("items")) return payload;
        checkCode(payload);
        JsonNode result = payload.has("body") ? payload.path("body") : payload;
        if (result != payload && result.has("code")) checkCode(result);
        if (visits && result.has("items")) return result;
        if (!visits && !result.has("code")) throw invalidResponse();
        return requireData(result);
    }

    private JsonNode requireData(JsonNode result) {
        if (!result.hasNonNull("data")) throw invalidResponse();
        return result.get("data");
    }

    private void checkCode(JsonNode node) {
        String code = node == null ? "" : node.path("code").asText();
        if ("401".equals(code) || "403".equals(code)) {
            throw new ConflictException("EMR-PHIS-SESSION", "PHIS会话已失效，请重新登录后台");
        }
        if (!"200".equals(code)) throw invalidResponse();
    }

    private ServiceUnavailableException invalidResponse() {
        return new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 服务返回业务错误或响应结构异常");
    }
}
