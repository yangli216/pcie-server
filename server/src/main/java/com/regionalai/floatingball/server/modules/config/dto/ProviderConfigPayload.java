package com.regionalai.floatingball.server.modules.config.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.util.AesUtils;
import com.regionalai.floatingball.server.modules.ai.service.AntDigitalLlmClient;
import lombok.Data;
import org.springframework.util.StringUtils;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class ProviderConfigPayload {

    private static final ObjectMapper SHARED_MAPPER = new ObjectMapper();

    private String accessKey;
    private String secretKey;
    private String customCode;
    private String productInstanceId;
    private String prodCode;
    private Boolean productInstanceCamel;

    public static ProviderConfigPayload decrypt(AesUtils aesUtils, String encrypted) {
        if (!StringUtils.hasText(encrypted)) {
            return new ProviderConfigPayload();
        }
        String plain = aesUtils.decrypt(encrypted);
        if (!StringUtils.hasText(plain)) {
            return new ProviderConfigPayload();
        }
        try {
            ProviderConfigPayload parsed = SHARED_MAPPER.readValue(plain, ProviderConfigPayload.class);
            return parsed == null ? new ProviderConfigPayload() : parsed;
        } catch (Exception ex) {
            return new ProviderConfigPayload();
        }
    }

    public String encrypt(AesUtils aesUtils) {
        try {
            return aesUtils.encrypt(SHARED_MAPPER.writeValueAsString(this));
        } catch (Exception ex) {
            throw new IllegalStateException("序列化服务商扩展配置失败", ex);
        }
    }

    public boolean hasAntDigitalFields() {
        return StringUtils.hasText(accessKey)
            || StringUtils.hasText(secretKey)
            || StringUtils.hasText(customCode)
            || StringUtils.hasText(productInstanceId)
            || StringUtils.hasText(prodCode);
    }

    public String resolvedProdCode() {
        return StringUtils.hasText(prodCode) ? prodCode.trim() : AntDigitalLlmClient.DEFAULT_PROD_CODE;
    }

    public String resolvedProductInstanceId() {
        return StringUtils.hasText(productInstanceId)
            ? productInstanceId.trim()
            : AntDigitalLlmClient.DEFAULT_PRODUCT_INSTANCE_ID;
    }

    public boolean resolvedProductInstanceCamel() {
        return !Boolean.FALSE.equals(productInstanceCamel);
    }
}
