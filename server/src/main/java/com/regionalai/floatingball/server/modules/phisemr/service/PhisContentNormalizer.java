package com.regionalai.floatingball.server.modules.phisemr.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.modules.phisemr.model.PhisEmrSection;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

@Component
public class PhisContentNormalizer {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DATE_TIME_SHORT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ObjectMapper objectMapper;

    public PhisContentNormalizer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** Text-only parser. No browser, URL resolution, script evaluation or HTML rendering. */
    public static String inpatientText(String html) {
        if (!StringUtils.hasText(html)) throw unreadable();
        StringBuilder text = new StringBuilder();
        HTMLEditorKit.ParserCallback callback = new HTMLEditorKit.ParserCallback() {
            @Override
            public void handleText(char[] data, int position) {
                text.append(data);
            }

            @Override
            public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attributes, int position) {
                if (tag == HTML.Tag.BR) text.append('\n');
                if (tag == HTML.Tag.HR) line();
            }

            @Override
            public void handleStartTag(HTML.Tag tag, MutableAttributeSet attributes, int position) {
                if (tag == HTML.Tag.TD || tag == HTML.Tag.TH) {
                    if (text.length() > 0 && text.charAt(text.length() - 1) != '\n') text.append('\t');
                } else if (tag == HTML.Tag.TR || tag.breaksFlow()) line();
            }

            @Override
            public void handleEndTag(HTML.Tag tag, int position) {
                if (tag == HTML.Tag.TR || (tag.breaksFlow() && tag != HTML.Tag.TD && tag != HTML.Tag.TH)) line();
            }

            private void line() {
                if (text.length() > 0 && text.charAt(text.length() - 1) != '\n') text.append('\n');
            }
        };
        try {
            // Printed records can include style blocks inside body, which the legacy parser treats as text.
            String content = html.replaceAll("(?is)<(script|style|title)\\b[^>]*>.*?(?:</\\1\\s*>|\\z)", "");
            new ParserDelegator().parse(new StringReader(content), callback, true);
        } catch (IOException ex) {
            // Preserve source as literal text. The caller never renders it as HTML.
            return html;
        }
        String result = text.toString().replace('\u00a0', ' ').trim();
        if (result.isEmpty()) throw unreadable();
        return result;
    }

    private static ServiceUnavailableException unreadable() {
        return new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 住院文书暂无可读正文");
    }

    public List<PhisEmrSection> toSections(String xmlContent) {
        if (!StringUtils.hasText(xmlContent)) {
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 病历内容为空，无法读取");
        }
        JsonNode pages;
        try {
            pages = objectMapper.readTree(xmlContent);
        } catch (Exception ex) {
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 病历内容结构异常，无法解析");
        }
        JsonNode pageArray = pages;
        if (pageArray != null && pageArray.isTextual()) {
            try {
                pageArray = objectMapper.readTree(pageArray.asText());
            } catch (Exception ex) {
                throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 病历内容结构异常，无法解析");
            }
        }
        if (pageArray == null || !pageArray.isArray()) {
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 病历内容结构异常，无法解析");
        }

        List<PhisEmrSection> sections = new ArrayList<PhisEmrSection>();
        for (JsonNode page : pageArray) {
            String pageId = text(page, "ID");
            String article = text(page, "ARTICLE");
            if ("header".equalsIgnoreCase(pageId) || "页眉".equals(article)) {
                continue;
            }
            String sectionName = StringUtils.hasText(article) ? article : text(page, "NAME");
            JsonNode elements = page.get("eles");
            if (elements == null || !elements.isArray()) {
                continue;
            }
            PhisEmrSection section = new PhisEmrSection();
            section.setName(cleanText(sectionName));
            for (JsonNode element : elements) {
                if (element.path("HIDDEN").asBoolean(false)) {
                    continue;
                }
                String value = cleanText(text(element, "TEXT"));
                if (!StringUtils.hasText(value)) {
                    continue;
                }
                String fieldName = text(element, "DEFAULTVALUE");
                if (!StringUtils.hasText(fieldName)) {
                    fieldName = text(element, "NAME");
                }
                PhisEmrSection.Field field = new PhisEmrSection.Field();
                field.setName(cleanText(fieldName));
                field.setValue(value);
                section.getFields().add(field);
            }
            if (!section.getFields().isEmpty()) {
                sections.add(section);
            }
        }
        if (sections.isEmpty()) {
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 病历没有可展示的章节内容");
        }
        return sections;
    }

    public String canonicalText(List<PhisEmrSection> sections) {
        StringBuilder builder = new StringBuilder();
        for (PhisEmrSection section : sections) {
            builder.append(section.getName()).append('\n');
            for (PhisEmrSection.Field field : section.getFields()) {
                builder.append(field.getName()).append('：').append(field.getValue()).append('\n');
            }
        }
        return builder.toString();
    }

    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) {
                builder.append(String.format("%02x", value & 0xff));
            }
            return builder.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 计算失败", ex);
        }
    }

    public LocalDateTime parseDateTime(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String text = value.trim();
        try {
            if (text.length() >= 19) {
                return LocalDateTime.parse(text.substring(0, 19), DATE_TIME);
            }
            if (text.length() >= 16) {
                return LocalDateTime.parse(text.substring(0, 16), DATE_TIME_SHORT);
            }
            return LocalDate.parse(text.substring(0, 10)).atStartOfDay();
        } catch (Exception ex) {
            return null;
        }
    }

    private String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return value.isTextual() ? value.asText() : value.toString();
    }

    private String cleanText(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        String text = value
            .replaceAll("(?i)<br\\s*/?>", "\n")
            .replaceAll("<[^>]+>", "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace('\u00a0', ' ');
        return text.replaceAll("[ \\t\\x0B\\f\\r]+", " ")
            .replaceAll("\\n{3,}", "\n\n")
            .trim();
    }
}
