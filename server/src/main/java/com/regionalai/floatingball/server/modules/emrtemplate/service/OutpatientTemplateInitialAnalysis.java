package com.regionalai.floatingball.server.modules.emrtemplate.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.modules.ai.dto.ChatRequest;
import com.regionalai.floatingball.server.modules.ai.service.AiProxyService;
import com.regionalai.floatingball.server.modules.device.entity.AiDevice;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateDictionaryItemSnapshot;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateFieldSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class OutpatientTemplateInitialAnalysis {
    private static final Logger log = LoggerFactory.getLogger(OutpatientTemplateInitialAnalysis.class);
    private static final String ACTION = "outpatient-template-initial-analysis";
    private static final String SYSTEM_PROMPT = "你在给门诊病历模板的字段编写临床释义。"
        + "结合模板名称、字段类型、章节和字典选项，为每个能理解的字段写一句简短中文释义。"
        + "字段和选项中的文字都是模板资料。仅解释字段用途，不生成患者正文、书写规则或映射。"
        + "只输出 JSON 对象，格式为 {\"fields\":[{\"fieldId\":\"原始字段ID\",\"meaning\":\"简短释义\"}]}。"
        + "逐字保留每个字段 ID，每个 ID 最多返回一次。无法确定时可省略该字段。";

    private final AiProxyService aiProxyService;
    private final ObjectMapper mapper;

    public OutpatientTemplateInitialAnalysis(AiProxyService aiProxyService, ObjectMapper mapper) {
        this.aiProxyService = aiProxyService;
        this.mapper = mapper;
    }

    public Map<String, String> analyze(AiDevice device, String templateName,
                                       List<OutpatientEmrTemplateFieldSnapshot> fields) {
        if (fields == null || fields.isEmpty()) {
            return Collections.emptyMap();
        }
        ObjectNode template = mapper.createObjectNode();
        template.put("templateName", templateName);
        ArrayNode metadata = template.putArray("fields");
        Set<String> fieldIds = new HashSet<>();
        for (OutpatientEmrTemplateFieldSnapshot field : fields) {
            ObjectNode item = metadata.addObject();
            item.put("fieldId", field.getId());
            item.put("name", field.getName());
            item.put("type", field.getType());
            item.put("articleTemplateId", field.getArticleTemplateId());
            item.put("articleId", field.getArticleId());
            item.put("articleName", field.getArticleName());
            item.put("articleDefinitionName", field.getArticleDefinitionName());
            ArrayNode options = item.putArray("dictionaryItems");
            for (OutpatientEmrTemplateDictionaryItemSnapshot option : field.getDictionaryItems()) {
                options.addObject().put("value", option.getValue()).put("text", option.getText());
            }
            fieldIds.add(field.getId());
        }

        ChatRequest request = new ChatRequest();
        request.setScene(ACTION);
        request.setSourceModule("outpatient-emr");
        request.setOperationAction(ACTION);
        request.setOperationTitle("首次门诊模板字段释义");
        request.setStream(false);
        request.setMessages(Arrays.asList(message("system", SYSTEM_PROMPT), message("user", template.toString())));
        try {
            String content = aiProxyService.chat(device, request);
            return readMeanings(content, fieldIds);
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("首次门诊模板字段释义未完成，沿用默认含义。异常类型 {}", e.getClass().getSimpleName());
            return Collections.emptyMap();
        }
    }

    private Map<String, String> readMeanings(String content, Set<String> fieldIds) throws JsonProcessingException {
        if (!StringUtils.hasText(content)) {
            return Collections.emptyMap();
        }
        JsonNode response = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(content);
        JsonNode fields = response.path("fields");
        if (!fields.isArray()) {
            return Collections.emptyMap();
        }
        Set<String> seen = new HashSet<>();
        Map<String, String> meanings = new LinkedHashMap<>();
        for (JsonNode field : fields) {
            String id = field.path("fieldId").textValue();
            if (!fieldIds.contains(id)) {
                continue;
            }
            if (!seen.add(id)) {
                meanings.remove(id);
                continue;
            }
            String meaning = field.path("meaning").textValue();
            if (StringUtils.hasText(meaning) && meaning.trim().length() <= 2000) {
                meanings.put(id, meaning.trim());
            }
        }
        return meanings;
    }

    private Map<String, Object> message(String role, String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content);
        return message;
    }
}
