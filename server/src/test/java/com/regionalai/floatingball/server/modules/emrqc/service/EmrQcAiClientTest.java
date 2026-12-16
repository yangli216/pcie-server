package com.regionalai.floatingball.server.modules.emrqc.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.modules.emrqc.config.EmrQcProperties;
import com.regionalai.floatingball.server.modules.emrqc.dto.EmrQcAnalysisVO;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class EmrQcAiClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final EmrQcAiClient client = new EmrQcAiClient(
        objectMapper, mock(OutboundSecurityService.class), new EmrQcProperties());

    @Test
    void parseResultOrdersNineDimensionsAndCalculatesTotalOnServer() {
        ObjectNode payload = validPayload();
        List<EmrQcRubric.Spec> specs = EmrQcRubric.dimensions();
        ArrayNode reversed = payload.putArray("dimensions");
        for (int index = specs.size() - 1; index >= 0; index--) {
            EmrQcRubric.Spec spec = specs.get(index);
            reversed.addObject()
                .put("code", spec.getCode())
                .put("score", spec.getWeight())
                .put("summary", spec.getName());
        }
        payload.put("score", 1);
        ((ObjectNode) payload.get("findings").get(0)).put("ignored", true);

        EmrQcAiClient.Result result = parse(payload);

        assertEquals(100, result.getScore());
        assertEquals(100, EmrQcRubric.totalWeight());
        assertEquals(9, result.getDimensions().size());
        for (int index = 0; index < specs.size(); index++) {
            EmrQcAnalysisVO.Dimension dimension = result.getDimensions().get(index);
            assertEquals(specs.get(index).getCode(), dimension.getCode());
            assertEquals(specs.get(index).getWeight(), dimension.getWeight());
            assertEquals(specs.get(index).getWeight(), dimension.getScore());
        }
        assertEquals("其他", result.getFindings().get(0).getCategory());
        assertEquals(3, result.getFindings().get(0).getDeduction());
        assertEquals(Boolean.FALSE, result.getFindings().get(0).getIgnored());
    }

    @Test
    void parseResultRejectsMissingDuplicateUnknownAndInvalidScores() {
        ObjectNode missing = validPayload();
        ((ArrayNode) missing.get("dimensions")).remove(0);
        assertInvalid(missing);

        ObjectNode duplicate = validPayload();
        ((ArrayNode) duplicate.get("dimensions")).add(duplicate.get("dimensions").get(0).deepCopy());
        assertInvalid(duplicate);

        ObjectNode unknown = validPayload();
        ((ArrayNode) unknown.get("dimensions")).addObject().put("code", "unknown").put("score", 1);
        assertInvalid(unknown);

        ObjectNode outOfRange = validPayload();
        ((ObjectNode) outOfRange.get("dimensions").get(0)).put("score", 11);
        assertInvalid(outOfRange);

        ObjectNode fractional = validPayload();
        ((ObjectNode) fractional.get("dimensions").get(0)).put("score", 9.5);
        assertInvalid(fractional);
    }

    @Test
    void parseResultRejectsMissingFractionalOutOfRangeAndUnknownFindingDeductions() {
        ObjectNode missing = validPayload();
        ((ObjectNode) missing.get("findings").get(0)).remove("deduction");
        assertInvalid(missing);

        ObjectNode fractional = validPayload();
        ((ObjectNode) fractional.get("findings").get(0)).put("deduction", 2.5);
        assertInvalid(fractional);

        ObjectNode negative = validPayload();
        ((ObjectNode) negative.get("findings").get(0)).put("deduction", -1);
        assertInvalid(negative);

        ObjectNode outOfRange = validPayload();
        ((ObjectNode) outOfRange.get("findings").get(0)).put("deduction", 6);
        assertInvalid(outOfRange);

        ObjectNode unknownCategory = validPayload();
        ((ObjectNode) unknownCategory.get("findings").get(0)).put("category", "未知分类");
        assertInvalid(unknownCategory);
    }

    @Test
    void promptsAiToUseCrossSectionEvidenceAndDistinguishMaskedFromMissing() {
        List<java.util.Map<String, Object>> messages = ReflectionTestUtils.invokeMethod(client, "messages", "主诉：外阴瘙痒1个月\n婚育史：已婚已育");
        String instructions = (String) messages.get(0).get("content");
        org.assertj.core.api.Assertions.assertThat(instructions).contains("脱敏占位符", "上下文未提供表示未知", "综合所有章节", "婚育史", "复查", "1个月", "月经史单独成章", "出生年月、联系电话、工作单位和地址", "明确不检查、不提示缺失、不扣分", "结构化章节可能不包含预览中的全部内容");
        org.assertj.core.api.Assertions.assertThat((String) messages.get(1).get("content")).contains("外阴瘙痒1个月", "已婚已育");
    }

    @Test
    void refusesToAnalyzeTruncatedInput() {
        char[] chars = new char[24001];
        java.util.Arrays.fill(chars, '病');
        assertThrows(ServiceUnavailableException.class,
            () -> ReflectionTestUtils.invokeMethod(client, "messages", new String(chars)));
    }

    @Test
    void diagnosisRuleKeepsItsStableCodeAndRejectsWrongDeductionCategoryOrUnknownCode() {
        ObjectNode payload = validPayload();
        ObjectNode finding = (ObjectNode) payload.get("findings").get(0);
        finding.put("ruleCode", EmrQcChiefComplaintRules.DIAGNOSIS).put("category", "主诉").put("deduction", 1);
        assertEquals(EmrQcChiefComplaintRules.DIAGNOSIS, parse(payload).getFindings().get(0).getRuleCode());
        finding.put("deduction", 2); assertInvalid(payload);
        finding.put("deduction", 1).put("category", "现病史"); assertInvalid(payload);
        finding.put("category", "主诉").put("ruleCode", "R-CHIEF-UNKNOWN"); assertInvalid(payload);
    }

    @Test
    void allergyFindingsRequireExactDeductionAndCategoryAndAreMutuallyExclusive() {
        ObjectNode payload = validPayload();
        ObjectNode finding = (ObjectNode) payload.get("findings").get(0);
        finding.put("ruleCode", EmrQcAllergyRules.MISSING).put("category", "患者基础信息").put("deduction", 5);
        assertEquals(5, parse(payload).getFindings().get(0).getDeduction());
        finding.put("deduction", 1); assertInvalid(payload);
        finding.put("ruleCode", EmrQcAllergyRules.INCOMPLETE);
        assertEquals(1, parse(payload).getFindings().get(0).getDeduction());
        finding.put("category", "既往史"); assertInvalid(payload);
        finding.put("category", "患者基础信息");
        ObjectNode duplicate = finding.deepCopy().put("issue", "同一表述完整度问题，另一种描述");
        ((ArrayNode) payload.get("findings")).add(duplicate);
        assertEquals(1, parse(payload).getFindings().size());
        duplicate.put("ruleCode", EmrQcAllergyRules.MISSING).put("deduction", 5);
        ((ArrayNode) payload.get("findings")).set(1, duplicate);
        assertInvalid(payload);
    }

    @Test
    void allergyPromptCoversCategoriesScopePositiveHistoryAndMissingEvidence() {
        List<java.util.Map<String, Object>> messages = ReflectionTestUtils.invokeMethod(client, "messages", "【过敏史固定字段证据】\n字段状态：已填写\n填写内容：青霉素过敏");
        org.assertj.core.api.Assertions.assertThat((String) messages.get(0).get("content"))
            .contains("明确为空", "扣5分", "deduction=1", "否认药物及食物过敏史", "无过敏史", "既往史中的过敏语句", "补充食物过敏情况", "补充药物过敏情况",
                "不得把已记录的阳性过敏建议改为否认", "具体药名", "具体食物", "两个过敏史规则互斥", "不扩展家族史", "未知", "字段标题本身不能代替填写内容",
                "明确阳性和明确否认均为已记录", "确实未记录仍按原标准判断", "必须综合全部内容", "相互矛盾记载时保留矛盾", "皮试阳性或阴性均不能自动等同于临床确诊过敏或排除过敏");
    }

    @Test
    void fakeSupplierResponseExercisesRealRequestPromptAndDiagnosisParser() throws Exception {
        com.regionalai.floatingball.server.common.outbound.OutboundSecurityProperties properties =
            new com.regionalai.floatingball.server.common.outbound.OutboundSecurityProperties();
        properties.setAllowAllHosts(true); properties.setAllowPrivateNetwork(true); properties.setAllowInsecureHttp(true);
        EmrQcAiClient realClient = new EmrQcAiClient(objectMapper, new OutboundSecurityService(properties), new EmrQcProperties());
        org.springframework.test.web.client.MockRestServiceServer server = org.springframework.test.web.client.MockRestServiceServer.createServer(
            (org.springframework.web.client.RestTemplate) ReflectionTestUtils.getField(realClient, "restTemplate"));
        ObjectNode payload = validPayload();
        ((ObjectNode) payload.get("findings").get(0)).put("ruleCode", EmrQcChiefComplaintRules.DIAGNOSIS)
            .put("category", "主诉").put("deduction", 1).put("excerpt", "阴道炎1周，要求配药")
            .put("suggestion", "改为外阴不适1周");
        ObjectNode response = objectMapper.createObjectNode();
        response.putArray("choices").addObject().putObject("message").put("content", payload.toString());
        server.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo("http://127.0.0.1:9999/chat/completions"))
            .andExpect(request -> {
                JsonNode body = objectMapper.readTree(((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString());
                String system = body.path("messages").get(0).path("content").asText();
                org.assertj.core.api.Assertions.assertThat(system).contains("不要求完全匹配PHIS", "现病史为空", "不是豁免条件", "无不适/无症状", "不得在findings再次报告", "deduction=1");
                org.assertj.core.api.Assertions.assertThat(body.path("messages").get(1).path("content").asText()).contains("外阴不适1周").doesNotContain("<p>");
            }).andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess(response.toString(), org.springframework.http.MediaType.APPLICATION_JSON));
        com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig config = new com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig();
        config.setBaseUrl("http://127.0.0.1:9999"); config.setApiKey("synthetic-test-key"); config.setModel("fake");
        EmrQcAiClient.Result result = realClient.analyze(config, "主诉：阴道炎1周，要求配药\n现病史：外阴不适1周");
        server.verify();
        assertEquals(EmrQcChiefComplaintRules.DIAGNOSIS, result.getFindings().get(0).getRuleCode());
        assertEquals(1, result.getFindings().get(0).getDeduction());
        assertEquals("改为外阴不适1周", result.getFindings().get(0).getSuggestion());
    }

    @Test
    void auxiliaryRuleRejectsWrongDeductionCategoryAndUnknownCode() {
        ObjectNode payload = validPayload();
        ObjectNode finding = (ObjectNode) payload.get("findings").get(0);
        finding.put("ruleCode", EmrQcRubric.AUX_RESULT_MISSING).put("category", "查体与辅助检查").put("deduction", 5);
        assertEquals(5, parse(payload).getFindings().get(0).getDeduction());
        finding.put("deduction", 10); assertInvalid(payload);
        finding.put("deduction", 1); assertInvalid(payload);
        finding.put("deduction", 5).put("category", "诊疗措施"); assertInvalid(payload);
        finding.put("category", "查体与辅助检查").put("ruleCode", "R-AUX-UNKNOWN"); assertInvalid(payload);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void fakeSupplierExercisesAuxiliaryRequestAndResponseContract(boolean missing) throws Exception {
        com.regionalai.floatingball.server.common.outbound.OutboundSecurityProperties properties = new com.regionalai.floatingball.server.common.outbound.OutboundSecurityProperties();
        properties.setAllowAllHosts(true); properties.setAllowPrivateNetwork(true); properties.setAllowInsecureHttp(true);
        EmrQcAiClient realClient = new EmrQcAiClient(objectMapper, new OutboundSecurityService(properties), new EmrQcProperties());
        org.springframework.test.web.client.MockRestServiceServer server = org.springframework.test.web.client.MockRestServiceServer.createServer(
            (org.springframework.web.client.RestTemplate) ReflectionTestUtils.getField(realClient, "restTemplate"));
        ObjectNode payload = validPayload(); ArrayNode findings = payload.putArray("findings");
        if (missing) {
            ObjectNode finding = findings.addObject().put("severity", "low").put("category", "查体与辅助检查")
                .put("ruleCode", EmrQcRubric.AUX_RESULT_MISSING).put("deduction", 5).put("issue", "辅助检查有项目但无结果")
                .put("excerpt", "血常规待回报").put("suggestion", "补充血常规检查结果");
            findings.add(finding.deepCopy().put("issue", "同一缺结果问题的另一种描述"));
        }
        ObjectNode response = objectMapper.createObjectNode();
        response.putArray("choices").addObject().putObject("message").put("content", payload.toString());
        server.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo("http://127.0.0.1:9998/chat/completions"))
            .andExpect(request -> {
                JsonNode body = objectMapper.readTree(((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString());
                org.assertj.core.api.Assertions.assertThat(body.path("messages").get(0).path("content").asText())
                    .contains("取消‘报告已回’前置条件", "不区分接口导入或医生手填", "未开任何检验检查", "不强制逐项项目匹配", "待回报", "未回报", "不按13项累计", "deduction=5", "不设外送");
                org.assertj.core.api.Assertions.assertThat(body.path("messages").get(1).path("content").asText()).contains("血常规").doesNotContain("<p>");
            }).andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess(response.toString(), org.springframework.http.MediaType.APPLICATION_JSON));
        com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig config = new com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig();
        config.setBaseUrl("http://127.0.0.1:9998"); config.setApiKey("synthetic-test-key"); config.setModel("fake");
        EmrQcAiClient.Result result = realClient.analyze(config, "诊疗措施：已开血常规\n辅助检查：" + (missing ? "血常规待回报" : "血常规正常"));
        server.verify();
        assertEquals(missing ? 1 : 0, result.getFindings().size());
        if (missing) {
            assertEquals(EmrQcRubric.AUX_RESULT_MISSING, result.getFindings().get(0).getRuleCode());
            assertEquals(5, result.getFindings().get(0).getDeduction());
            assertEquals("补充血常规检查结果", result.getFindings().get(0).getSuggestion());
        }
    }

    @Test
    void integratedRulesAcceptAllergyAuxiliaryAndChiefFindingsTogetherWithoutDoubleCounting() {
        ObjectNode payload = validPayload();
        ArrayNode findings = payload.putArray("findings");
        findings.addObject().put("severity", "low").put("category", "患者基础信息")
            .put("ruleCode", EmrQcAllergyRules.INCOMPLETE).put("deduction", 1).put("issue", "过敏史未区分类别");
        ObjectNode auxiliary = findings.addObject().put("severity", "low").put("category", "查体与辅助检查")
            .put("ruleCode", EmrQcRubric.AUX_RESULT_MISSING).put("deduction", 5).put("issue", "项目无结果");
        findings.add(auxiliary.deepCopy().put("issue", "同一项目问题的另一种文案"));
        findings.addObject().put("severity", "low").put("category", "主诉")
            .put("ruleCode", EmrQcChiefComplaintRules.DIAGNOSIS).put("deduction", 1).put("issue", "诊断名代替症状");
        EmrQcAiClient.Result result = parse(payload);
        assertEquals(3, result.getFindings().size());
        EmrQcRubric.scoreFromFindings(result.getDimensions(), result.getFindings());
        assertEquals(93, result.getDimensions().stream().mapToInt(EmrQcAnalysisVO.Dimension::getScore).sum());
    }

    @Test
    void analyzeSupportsAntDigitalLlmProvider() {
        com.regionalai.floatingball.server.modules.ai.service.AntDigitalLlmClient antClient =
            mock(com.regionalai.floatingball.server.modules.ai.service.AntDigitalLlmClient.class);
        EmrQcAiClient emrClient = new EmrQcAiClient(objectMapper, mock(OutboundSecurityService.class), new EmrQcProperties(), antClient);

        ObjectNode qcPayload = validPayload();
        org.mockito.Mockito.when(antClient.chatOnce(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyMap(),
            org.mockito.ArgumentMatchers.eq("AI病历质控")
        )).thenReturn(new com.regionalai.floatingball.server.modules.ai.service.AntDigitalLlmClient.ChatOnceResult(
            qcPayload.toString(), null, "raw"
        ));

        com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig config =
            new com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig();
        config.setProvider("antdigital-llm");
        config.setBaseUrl("https://stream-openapi.antdigital.com/gateway-stream.do");
        config.setModel("DTMedicus-LLM");
        config.setAntAccessKey("ak");
        config.setAntSecretKey("sk");
        config.setAntCustomCode("BXLYFNGB");
        config.setAntProductInstanceId("intellidoctor-skmedisaas-prod");
        config.setAntProdCode("SKINTELLIDOCTOR");
        config.setAntProductInstanceCamel(Boolean.TRUE);

        EmrQcAiClient.Result result = emrClient.analyze(config, "主诉：咳嗽3天");

        assertEquals(9, result.getDimensions().size());
        assertEquals(1, result.getFindings().size());
    }

    private ObjectNode validPayload() {
        ObjectNode root = objectMapper.createObjectNode();
        ArrayNode dimensions = root.putArray("dimensions");
        for (EmrQcRubric.Spec spec : EmrQcRubric.dimensions()) {
            dimensions.addObject()
                .put("code", spec.getCode())
                .put("score", spec.getWeight())
                .put("summary", spec.getName());
        }
        root.putArray("findings").addObject()
            .put("severity", "low")
            .put("category", "其他")
            .put("issue", "测试问题")
            .put("suggestion", "测试建议")
            .put("deduction", 3);
        return root;
    }

    private EmrQcAiClient.Result parse(JsonNode payload) {
        return ReflectionTestUtils.invokeMethod(client, "parseResult", payload.toString());
    }

    private void assertInvalid(ObjectNode payload) {
        ServiceUnavailableException exception = assertThrows(ServiceUnavailableException.class,
            () -> parse(payload));
        assertEquals("EMR-QC-UNAVAILABLE", exception.getCode());
    }
}
