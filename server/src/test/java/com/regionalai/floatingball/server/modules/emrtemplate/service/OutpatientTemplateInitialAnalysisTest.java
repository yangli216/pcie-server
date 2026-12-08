package com.regionalai.floatingball.server.modules.emrtemplate.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.modules.ai.dto.ChatRequest;
import com.regionalai.floatingball.server.modules.ai.service.AiProxyService;
import com.regionalai.floatingball.server.modules.device.entity.AiDevice;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateDictionaryItemSnapshot;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateFieldSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OutpatientTemplateInitialAnalysisTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AiProxyService proxy = mock(AiProxyService.class);
    private final AiDevice device = new AiDevice();
    private final OutpatientTemplateInitialAnalysis analysis = new OutpatientTemplateInitialAnalysis(proxy, mapper);

    @Test
    void sendsOnlyTemplateMetadataInOneDeviceRequestAndKeepsUnambiguousKnownFieldMeanings() throws Exception {
        OutpatientEmrTemplateFieldSnapshot route = field("route/1");
        route.setName("给药方式");
        route.setType("select");
        route.setArticleTemplateId("visit-template");
        route.setArticleId("rx");
        route.setArticleName("处方");
        route.setArticleDefinitionName(" 药物使用 ");
        route.setBaselineValue("合成病例中的实际值");
        route.setBaselineDictionaryValue("本次选中的合成值");
        route.setAiSuitable(false);
        route.setReadonly(true);
        route.setRecordField("syntheticMapping");
        OutpatientEmrTemplateDictionaryItemSnapshot option = new OutpatientEmrTemplateDictionaryItemSnapshot();
        option.setText("口服");
        option.setValue("PO");
        route.setDictionaryItems(Collections.singletonList(option));
        List<OutpatientEmrTemplateFieldSnapshot> fields = Arrays.asList(
            route, field("route/2"), field("invalid"), field("omitted"));
        when(proxy.chat(same(device), any())).thenReturn("{\"fields\":["
            + "{\"fieldId\":\"route/2\",\"meaning\":\"第一个解释\"},"
            + "{\"fieldId\":\"route/1\",\"meaning\":\" 给药途径 \",\"aiSuitable\":true,\"recordField\":\"wrong\"},"
            + "{\"fieldId\":\"route/2\",\"meaning\":\"第二个解释\"},"
            + "{\"fieldId\":\"invalid\",\"meaning\":42},null,{},"
            + "{\"fieldId\":\"unknown\",\"meaning\":\"模型杜撰字段\"}]}");

        Map<String, String> results = analysis.analyze(device, "合成用药模板", fields);

        assertEquals(Collections.singletonMap("route/1", "给药途径"), results);
        assertFalse(route.getAiSuitable());
        assertTrue(route.getReadonly());
        assertEquals("syntheticMapping", route.getRecordField());
        ArgumentCaptor<ChatRequest> capture = ArgumentCaptor.forClass(ChatRequest.class);
        verify(proxy).chat(same(device), capture.capture());
        verifyNoMoreInteractions(proxy);
        ChatRequest request = capture.getValue();
        assertEquals("outpatient-template-initial-analysis", request.getScene());
        assertEquals("outpatient-template-initial-analysis", request.getOperationAction());
        assertEquals("outpatient-emr", request.getSourceModule());
        assertEquals("首次门诊模板字段释义", request.getOperationTitle());
        assertNull(request.getConsultationId());
        assertEquals(2, request.getMessages().size());
        assertEquals("system", request.getMessages().get(0).get("role"));
        assertEquals("user", request.getMessages().get(1).get("role"));
        JsonNode input = mapper.readTree((String) request.getMessages().get(1).get("content"));
        assertEquals("合成用药模板", input.path("templateName").textValue());
        assertEquals(4, input.path("fields").size());
        assertEquals(mapper.readTree("{\"fieldId\":\"route/1\",\"name\":\"给药方式\",\"type\":\"select\","
            + "\"articleTemplateId\":\"visit-template\",\"articleId\":\"rx\",\"articleName\":\"处方\","
            + "\"articleDefinitionName\":\" 药物使用 \",\"dictionaryItems\":[{\"value\":\"PO\",\"text\":\"口服\"}]}"),
            input.path("fields").get(0));
    }

    @Test
    void modelFailureReturnsNoMeaningsAfterOneCall() {
        when(proxy.chat(same(device), any())).thenThrow(new BusinessException("合成模型不可用"));
        assertTrue(analysis.analyze(device, "合成模板", Collections.singletonList(field("a"))).isEmpty());
        verify(proxy).chat(same(device), any());
        verifyNoMoreInteractions(proxy);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"不是 JSON", "{\"fields\":{}}", "{\"fields\":[{\"fieldId\":\"a\",\"meaning\":\"释义\"}]} {}"})
    void unusableAnswerReturnsNoMeaningsAfterOneCall(String content) {
        when(proxy.chat(same(device), any())).thenReturn(content);
        assertTrue(analysis.analyze(device, "合成模板", Collections.singletonList(field("a"))).isEmpty());
        verify(proxy).chat(same(device), any());
        verifyNoMoreInteractions(proxy);
    }

    @Test
    void emptyTemplateDoesNotCallTheModel() {
        assertTrue(analysis.analyze(device, "合成模板", Collections.emptyList()).isEmpty());
        verifyNoInteractions(proxy);
    }

    private OutpatientEmrTemplateFieldSnapshot field(String id) {
        OutpatientEmrTemplateFieldSnapshot field = new OutpatientEmrTemplateFieldSnapshot();
        field.setId(id);
        field.setDictionaryItems(Collections.emptyList());
        return field;
    }
}
