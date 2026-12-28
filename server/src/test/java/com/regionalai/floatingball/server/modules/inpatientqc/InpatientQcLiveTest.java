package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Collections;
import java.util.concurrent.TimeUnit;

import static com.regionalai.floatingball.server.modules.inpatientqc.InpatientQcFixture.ROOT;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class InpatientQcLiveTest {
    private static final String STAY = ROOT + "/records/STAY-10001";
    private CombinedQcFixture fixture;
    private MockMvc mvc;
    private InpatientQcLoopback wire;

    @BeforeEach
    void setup() throws Exception {
        fixture = new CombinedQcFixture(true);
        wire = fixture.loopback;
        mvc = fixture.mvc;
        AdminContextHolder.set(fixture.inpatient.user);
    }

    @AfterEach
    void cleanup() {
        if (fixture != null) {
            fixture.close();
            assertNull(wire.protocolFailure, "unexpected method, authorization, identifier or request");
        }
    }

    private ResultActions analyze() throws Exception {
        return mvc.perform(post(STAY + "/analyze").contentType("application/json")
            .content("{\"documentId\":\"STAY-10001-0\",\"score\":99}"));
    }

    private JsonNode data(ResultActions response) throws Exception {
        return fixture.inpatient.json.readTree(response.andExpect(status().isOk()).andReturn()
            .getResponse().getContentAsByteArray()).path("data");
    }

    @Test
    void realSpringWiringAndSameLoginFromHistoryToEvidenceReviewAndLog() throws Exception {
        assertEquals(PhisQcSource.class, wire.context.getBean(QcSource.class).getClass());
        assertEquals(AiQcReader.class, wire.context.getBean(QcReader.class).getClass());
        assertThrows(IllegalStateException.class, () -> new QcAccess(true, true, fixture.inpatient.sessions, null));
        mvc.perform(get(ROOT + "/session")).andExpect(jsonPath("$.data.enabled").value(true))
            .andExpect(jsonPath("$.data.simulation").value(false));
        mvc.perform(get("/admin/api/emr-qc/records")).andExpect(jsonPath("$.data.records[0].idMedrecdoc").value("OP-SIM"));
        mvc.perform(get(ROOT + "/records")).andExpect(jsonPath("$.data.total").value(2))
            .andExpect(jsonPath("$.data.records[0].expected").value(4))
            .andExpect(jsonPath("$.data.records[0].canAnalyze").value(true))
            .andExpect(jsonPath("$.data.records[0].record.documents[0].type").value("入院记录"))
            .andExpect(jsonPath("$.data.records[0].record.documents[0].body").doesNotExist());
        assertFalse(wire.reads.contains("getMedContentLook"));
        mvc.perform(get(STAY + "/documents/STAY-10002-0")).andExpect(status().isBadRequest());
        assertFalse(wire.reads.contains("getMedContentLook"));
        mvc.perform(get(STAY + "/documents/STAY-10001-0")).andExpect(status().isOk());
        assertTrue(wire.prompts.isEmpty());
        JsonNode detail = data(analyze());
        assertEquals(0.5, detail.at("/result/deductions").asDouble());
        assertEquals("昨日在社区门诊口服止咳药", detail.at("/result/issues/0/evidence/0/evidence").asText());
        assertEquals("待核实", detail.at("/checks/0/verdict").asText());
        assertEquals("入院前诊疗", detail.at("/clauseLabels/04.3").asText());
        assertEquals("medium", detail.at("/result/issues/0/evidence/0/severity").asText());
        assertEquals("核实治疗效果记录", detail.at("/result/issues/0/evidence/0/advice").asText());
        assertEquals(1, wire.prompts.size());
        JsonNode prompt = wire.prompts.get(0);
        assertEquals("D1", prompt.path("target").asText());
        assertEquals("43岁", prompt.at("/visit/inHosAge").asText());
        assertEquals("合成诊断", prompt.at("/visit/hosDiag").asText());
        assertFalse(detail.toString().contains("合成诊断"));
        assertEquals(5, prompt.path("documents").size());
        assertEquals("入院记录", prompt.at("/documents/D1/type").asText());
        assertTrue(prompt.at("/documents/D5/text").asText().contains("检验报告"));
        assertTrue(prompt.at("/documents/D1/text").asText().contains("[姓名]"));
        assertTrue(prompt.at("/rules/04.3").has("TREATMENT_EFFECT"));
        assertFalse(prompt.path("rules").has("13.1"));
        assertTrue(prompt.path("standard").asText().contains("入院前"));
        String url = STAY + "/issues/" + detail.at("/result/issues/0/id").asText() + "/ignore";
        String review = fixture.inpatient.json.createObjectNode().put("baseAnalysisId", detail.path("analysisId").asText())
            .put("reason", "合成复核").toString();
        mvc.perform(post(url).contentType("application/json").content(review))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.result.deductions").value(0));
        mvc.perform(post(url).contentType("application/json").content(review)).andExpect(status().isConflict());
        mvc.perform(get(ROOT + "/execution-logs")).andExpect(jsonPath("$.data.records[0].status").value("成功"));
        assertEquals(1, wire.prompts.size());
        wire.changedBody = "更新了依据";
        mvc.perform(get(STAY)).andExpect(jsonPath("$.data.analysisId").doesNotExist());
    }

    @Test
    void batchUsesAllFourDocumentTypesWithoutScoringSupportingReport() throws Exception {
        runComparisonPair();
        assertEquals(8, wire.prompts.size());
        assertEquals(35, wire.prompts.stream().limit(4).mapToInt(p -> p.path("rules").size()).sum());
        for (JsonNode prompt : wire.prompts) {
            ArrayNode expected = fixture.inpatient.json.createArrayNode();
            prompt.path("rules").fieldNames().forEachRemaining(expected::add);
            assertEquals(expected, prompt.path("requiredClauses"));
        }
        mvc.perform(get(STAY)).andExpect(jsonPath("$.data.row.reviewed").value(4))
            .andExpect(jsonPath("$.data.row.status").value("已质控"));
        mvc.perform(get(ROOT + "/execution-logs")).andExpect(jsonPath("$.data.total").value(2));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void partialFailureRetriesOnlyFailedTargetAndDoesNotDuplicateDeductions(boolean draftsOnly) throws Exception {
        wire.draftsOnly = draftsOnly;
        wire.changeAnswer = answer -> {
            if ("D2".equals(answer.path("target").asText())) answer.remove("checks");
        };
        JsonNode first = runOneStay();
        assertEquals(1, first.path("failed").size());
        assertEquals("partial", first.path("status").asText());
        assertEquals(1, first.path("partialCount").asInt());
        assertEquals(4, wire.prompts.size());
        mvc.perform(get(STAY)).andExpect(jsonPath("$.data.row.reviewed").value(3))
            .andExpect(jsonPath("$.data.result.documentScores.length()").value(3))
            .andExpect(jsonPath("$.data.result.documentScores[?(@.documentId == 'STAY-10001-1')]").isEmpty())
            .andExpect(jsonPath("$.data.row.canResume").value(true));
        wire.changeAnswer = answer -> {};
        assertEquals(0, runOneStay().path("failed").size());
        assertEquals(5, wire.prompts.size());
        assertEquals("D2", wire.prompts.get(4).path("target").asText());
        mvc.perform(get(STAY)).andExpect(jsonPath("$.data.row.reviewed").value(4))
            .andExpect(jsonPath("$.data.result.documentScores.length()").value(4))
            .andExpect(jsonPath("$.data.result.deductions").value(0.5));
    }

    private JsonNode runOneStay() throws Exception {
        JsonNode task = data(mvc.perform(post(ROOT + "/tasks").contentType("application/json")
            .content("{\"admissionIds\":[\"STAY-10001\"]}")));
        String id = task.path("taskId").asText();
        long start = System.nanoTime();
        while (task.path("running").asBoolean() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10)) {
            Thread.sleep(100);
            task = data(mvc.perform(get(ROOT + "/tasks/" + id)));
        }
        assertEquals(1, task.path("finished").asInt());
        return task;
    }

    @Test
    void admissionPromptCoversTheFullChecklistAndLeavesCountingToTheServer() throws Exception {
        data(analyze());
        JsonNode input = wire.prompts.get(0);
        JsonNode clauses = input.path("requiredClauses");
        assertEquals(18, clauses.size());
        assertEquals("02.1", clauses.get(0).asText());
        assertEquals("10.2", clauses.get(17).asText());
        JsonNode quotes = input.path("quoteOptions");
        assertTrue(quotes.isObject() && quotes.size() > 0);
        assertTrue(quotes.has("Q1"));
        assertTrue(input.at("/documents/D1/isTarget").asBoolean());
        assertFalse(input.at("/documents/D2/isTarget").asBoolean(true));
        assertTrue(quotes.toString().contains("昨日在社区门诊口服止咳药"));
        assertFalse(quotes.toString().contains("[姓名]"));
        assertFalse(quotes.toString().contains("检验报告"));
        for (JsonNode quote : quotes) assertTrue(input.at("/documents/D1/text").asText().contains(quote.asText()));
        String standard = input.path("standard").asText();
        assertEquals(1, standard.split("评审范围", -1).length - 1);
        assertFalse(standard.contains("单位和次数"));
        assertFalse(standard.contains("扣分短句和次数"));
        for (JsonNode clause : clauses) assertTrue(standard.contains(clause.asText() + " "));
    }

    @Test
    void evidenceReferencesOnlyResolveWithinTheCurrentTargetAndPublishVerbatimText() throws Exception {
        wire.changeAnswer = answer -> {
            JsonNode options = wire.prompts.get(0).path("quoteOptions");
            answer.path("checks").forEach(check -> {
                if (!check.has("defect")) return;
                ObjectNode row = (ObjectNode) check;
                String text = row.remove("evidence").asText();
                options.fields().forEachRemaining(entry -> {
                    if (text.equals(entry.getValue().asText())) row.put("evidenceId", entry.getKey());
                });
            });
        };
        JsonNode result = data(analyze());
        assertEquals("昨日在社区门诊口服止咳药", result.at("/result/issues/0/evidence/0/evidence").asText());
        assertEquals(0.5, result.at("/result/deductions").asDouble());
        assertFalse(result.toString().contains("evidenceId"));
    }

    @Test
    void invalidOrAmbiguousReferencesCannotReplaceMissingOrFabricatedEvidence() throws Exception {
        for (String id : new String[]{"D2-Q1", "Q9999", "", "Q1"}) {
            wire.changeAnswer = answer -> answer.get("checks").forEach(check -> {
                if (!check.has("defect")) return;
                ObjectNode row = (ObjectNode) check;
                row.put("evidenceId", id);
                if ("Q1".equals(id)) row.put("evidence", "伪造的原文");
                else row.remove("evidence");
            });
            analyze().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("IPQC_AI_RESPONSE"));
        }
        mvc.perform(get(STAY)).andExpect(jsonPath("$.data.result").doesNotExist());
    }

    @Test
    void displayPriorityIsOptionalForLegacyAnswersAndCannotAffectScore() throws Exception {
        wire.changeAnswer = answer -> answer.get("checks").forEach(row -> {
            if (row.has("defect")) ((ObjectNode) row).put("severity", "critical");
        });
        analyze().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("IPQC_AI_RESPONSE"));
        wire.changeAnswer = answer -> answer.get("checks").forEach(row -> ((ObjectNode) row).remove("severity"));
        JsonNode result = data(analyze());
        assertEquals(0.5, result.at("/result/deductions").asDouble());
        assertFalse(result.at("/result/issues/0/evidence/0/severity").isTextual());
        wire.changeAnswer = answer -> answer.get("checks").forEach(row -> {
            if (row.has("defect")) ((ObjectNode) row).put("severity", "high");
        });
        assertEquals(0.5, data(analyze()).at("/result/deductions").asDouble());
    }

    @Test
    void aPendingClauseCannotCarryAnEventOrDefectAndPublishAScore() throws Exception {
        for (String field : new String[]{"event", "defect", "severity"}) {
            wire.changeAnswer = answer -> ((ObjectNode) answer.at("/checks/0")).put(field,
                "event".equals(field) ? "D1-1" : "severity".equals(field) ? "high" : "ADMISSION_LATE");
            analyze().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("IPQC_AI_RESPONSE"));
        }
        mvc.perform(get(STAY)).andExpect(jsonPath("$.data.result").doesNotExist());
    }

    @Test
    void malformedModelOutputOrSupplierFailureCannotAwardPointsOrUsePresetResults() throws Exception {
        wire.changeAnswer = answer -> answer.put("score", 100);
        analyze().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("IPQC_AI_RESPONSE"));
        wire.changeAnswer = answer -> ((ArrayNode) answer.get("checks")).remove(0);
        analyze().andExpect(status().isServiceUnavailable());
        wire.changeAnswer = answer -> answer.put("target", "D3");
        analyze().andExpect(status().isServiceUnavailable());
        wire.changeAnswer = answer -> ((ObjectNode) answer.at("/checks/0")).put("evidence", "伪造的原文");
        analyze().andExpect(status().isServiceUnavailable());
        wire.changeAnswer = answer -> answer.get("checks").forEach(row -> {
            if (row.has("defect")) ((ObjectNode) row).put("defect", "CRITICAL");
        });
        analyze().andExpect(status().isServiceUnavailable());
        wire.unavailable = true;
        analyze().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("IPQC_AI_UNAVAILABLE"));
        assertEquals(6, wire.prompts.size());
        wire.model.setApiKey(null);
        analyze().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("IPQC_AI_CONFIG"));
        assertEquals(6, wire.prompts.size());
        mvc.perform(get(STAY)).andExpect(jsonPath("$.data.result").doesNotExist());
    }

    @Test
    void invalidSessionOrContradictoryDocumentCannotReachModel() throws Exception {
        wire.empty = true;
        mvc.perform(get(ROOT + "/records")).andExpect(jsonPath("$.data.total").value(0));
        assertEquals(Collections.singletonList("queryHosVisitHistory"), wire.reads);
        wire.empty = false;
        wire.foreign = true;
        analyze().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("IPQC_DIRECTORY"));
        fixture.inpatient.user.setBbpRoleId("OTHER");
        mvc.perform(get(ROOT + "/records")).andExpect(status().isForbidden());
        assertTrue(wire.prompts.isEmpty());
    }

    @Test
    void rechecksEvenIfDirectoryUnchangedAndStopsAfterLogout() throws Exception {
        wire.changeAnswer = answer -> wire.changedBody = "分析期间已变更";
        analyze().andExpect(status().isConflict());
        mvc.perform(get(STAY)).andExpect(jsonPath("$.data.result").doesNotExist());
        wire.changeAnswer = answer -> fixture.inpatient.sessions.removeSession(fixture.inpatient.user.getAuthSessionId());
        analyze().andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMR-PHIS-SESSION"));
    }

    @Test
    void previewUsesSyntheticEvidenceWithRealReaderAndInstitutionDraftOnly() throws Exception {
        ObjectNode edit = fixture.inpatient.json.createObjectNode().put("baseRevision", 0).put("itemId", "04")
            .put("how", "逐段核对既往诊疗").put("supplement", "机构补充示例");
        mvc.perform(post(ROOT + "/standard/preview").contentType("application/json").content(edit.toString()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.admissionId").value("SIM-101"));
        assertTrue(wire.reads.isEmpty());
        assertEquals(1, wire.prompts.size());
        assertTrue(wire.prompts.get(0).path("standard").asText().contains("机构补充示例"));
        mvc.perform(get(ROOT + "/execution-logs")).andExpect(jsonPath("$.data.total").value(0));
    }

    private void runComparisonPair() throws Exception {
        JsonNode task = data(mvc.perform(post(ROOT + "/tasks").contentType("application/json")
            .content("{\"admissionIds\":[\"STAY-10001\",\"STAY-10002\"]}")));
        String taskId = task.path("taskId").asText();
        long before = System.nanoTime();
        while (task.path("running").asBoolean() && System.nanoTime() - before < TimeUnit.SECONDS.toNanos(15)) {
            Thread.sleep(100);
            task = data(mvc.perform(get(ROOT + "/tasks/" + taskId)));
        }
        assertEquals(2, task.path("finished").asInt());
        assertEquals(0, task.path("failed").size());
    }

    @Test
    void dischargeSummaryAndStandardTitleBothRunClause15() throws Exception {
        wire.model.setModel("Qwen3-32B");
        wire.compareDischargeTitles = true;
        runComparisonPair();
        assertEquals(8, wire.prompts.size());
        assertTrue(wire.prompts.stream().limit(4).anyMatch(p -> p.path("rules").has("15.1")));
        assertTrue(wire.prompts.stream().skip(4).anyMatch(p -> p.path("rules").has("15.1")));
        assertTrue(wire.prompts.stream().skip(4).allMatch(p ->
            "出院记录".equals(p.at("/documents/D4/type").asText()) &&
            !p.at("/documents/D4/text").asText().isEmpty()));
        mvc.perform(get(STAY))
            .andExpect(jsonPath("$.data.row.reviewed").value(4))
            .andExpect(jsonPath("$.data.row.expected").value(4))
            .andExpect(jsonPath("$.data.row.status").value("已质控"));
        mvc.perform(get(ROOT + "/records/STAY-10002"))
            .andExpect(jsonPath("$.data.row.record.documents[3].originalTitle").value("出院小结"))
            .andExpect(jsonPath("$.data.row.reviewed").value(4))
            .andExpect(jsonPath("$.data.row.expected").value(4))
            .andExpect(jsonPath("$.data.row.status").value("已质控"));
    }

    @Test
    void allDraftTargetsSupportSingleReviewAndResumeWithoutScoringTheSupportingReport() throws Exception {
        wire.draftsOnly = true;
        mvc.perform(get(STAY + "/documents/STAY-10001-0")).andExpect(status().isOk());
        mvc.perform(get(STAY))
            .andExpect(jsonPath("$.data.row.canAnalyze").value(true))
            .andExpect(jsonPath("$.data.row.draftCount").value(4))
            .andExpect(jsonPath("$.data.row.status").value("待质控"));
        mvc.perform(get(ROOT + "/records").param("status", "待质控")).andExpect(jsonPath("$.data.total").value(2));
        assertTrue(wire.prompts.isEmpty());
        analyze().andExpect(status().isOk())
            .andExpect(jsonPath("$.data.row.reviewed").value(1))
            .andExpect(jsonPath("$.data.row.canResume").value(true))
            .andExpect(jsonPath("$.data.row.status").value("部分质控"))
            .andExpect(jsonPath("$.data.result.documentScores[0].documentId").value("STAY-10001-0"))
            .andExpect(jsonPath("$.data.result.documentScores[0].deductions").value(0.5));
        assertEquals(0, runOneStay().path("failed").size());
        assertEquals(4, wire.prompts.size());
        for (int i = 0; i < 4; i++) {
            JsonNode prompt = wire.prompts.get(i);
            String target = "D" + (i + 1);
            assertEquals(target, prompt.path("target").asText());
            assertEquals("草稿", prompt.path("documents").path(target).path("state").asText());
            assertEquals("佐证", prompt.at("/documents/D5/state").asText());
        }
        mvc.perform(get(STAY))
            .andExpect(jsonPath("$.data.result.documentScores.length()").value(4))
            .andExpect(jsonPath("$.data.result.deductions").value(0.5))
            .andExpect(jsonPath("$.data.row.reviewed").value(4))
            .andExpect(jsonPath("$.data.row.draftCount").value(4))
            .andExpect(jsonPath("$.data.row.status").value("已质控"));
        mvc.perform(get(ROOT + "/records").param("status", "已质控")).andExpect(jsonPath("$.data.total").value(1));
        wire.changedBody = "草稿正文变更";
        mvc.perform(get(STAY)).andExpect(jsonPath("$.data.row.status").value("待质控"))
            .andExpect(jsonPath("$.data.result").doesNotExist());
    }

    @Test
    void mixedDraftsAreScoredInBatchAndFinalizationInvalidatesOnlyTheCurrentView() throws Exception {
        wire.draftDischarge = true;
        runComparisonPair();
        assertEquals(8, wire.prompts.size());
        assertEquals(2, wire.prompts.stream().filter(p -> p.path("rules").has("15.1")
            && "草稿".equals(p.at("/documents/D4/state").asText())).count());
        mvc.perform(get(STAY))
            .andExpect(jsonPath("$.data.result.documentScores.length()").value(4))
            .andExpect(jsonPath("$.data.result.documentScores[?(@.documentId == 'STAY-10001-3')]").isNotEmpty())
            .andExpect(jsonPath("$.data.row.draftCount").value(1))
            .andExpect(jsonPath("$.data.row.reviewed").value(4))
            .andExpect(jsonPath("$.data.row.status").value("已质控"))
            .andExpect(jsonPath("$.data.row.canResume").value(false));
        wire.draftDischarge = false;
        mvc.perform(get(STAY)).andExpect(jsonPath("$.data.row.status").value("待质控"))
            .andExpect(jsonPath("$.data.row.draftCount").value(0))
            .andExpect(jsonPath("$.data.analysisId").doesNotExist());
        String logId = data(mvc.perform(get(ROOT + "/execution-logs").param("admissionId", "STAY-10001")))
            .at("/records/0/executionId").asText();
        mvc.perform(get(ROOT + "/execution-logs/" + logId))
            .andExpect(jsonPath("$.data.documents[3].state").value("草稿"))
            .andExpect(jsonPath("$.data.documents[3].score.documentId").value("STAY-10001-3"))
            .andExpect(jsonPath("$.data.result.reviewed").value(4));
    }

    @Test
    void noDocumentsAndEvidenceOnlyHaveDistinctStatuses() throws Exception {
        wire.cohort = 135;
        JsonNode page = data(mvc.perform(get(ROOT + "/records").param("size", "10")));
        assertEquals(135, page.path("total").asInt());
        assertEquals(11, wire.reads.size());
        for (int index = 0; index <= 1; index++) {
            JsonNode row = page.path("records").get(index);
            assertEquals(index, row.at("/record/documents").size());
            assertEquals(index == 0 ? "暂无文书" : "仅有佐证", row.path("status").asText());
            assertEquals(0, row.get("expected").asInt());
            assertFalse(row.get("canAnalyze").asBoolean());
        }
    }

    @ParameterizedTest
    @CsvSource({"待质控,133", "另评,0", "暂无文书,1", "仅有佐证,1"})
    void statusFilterCompletesAcrossAHostBudgetBoundary(String statusFilter, int total) throws Exception {
        wire.cohort = 135;
        wire.shortWindow();
        mvc.perform(get(ROOT + "/records").param("size", "10").param("status", statusFilter))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(total));
        assertEquals(137, wire.reads.size());
        assertEquals(138, wire.attempts.get());
        assertTrue(wire.prompts.isEmpty());
    }
}
