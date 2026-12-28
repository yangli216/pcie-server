package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.JsonNode;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.modules.inpatientqc.QcExecutionLogs.Detail;
import com.regionalai.floatingball.server.modules.inpatientqc.QcExecutionLogs.Filter;
import com.regionalai.floatingball.server.modules.inpatientqc.QcExecutionLogs.Summary;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.regionalai.floatingball.server.modules.inpatientqc.InpatientQcFixture.ROOT;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class InpatientQcExecutionLogsTest {
    private static final String LOGS = ROOT + "/execution-logs";
    private InpatientQcFixture f;
    private QcAccess.Scope scope;
    private QcStandard.Sheet sheet;
    private MockMvc mvc;

    @BeforeEach
    void setup() throws Exception {
        f = new InpatientQcFixture();
        AdminContextHolder.set(f.user);
        scope = f.access.require();
        sheet = f.standard.get(scope);
        mvc = f.mvc();
    }

    @AfterEach
    void close() { f.close(); }

    private JsonNode data(ResultActions response) throws Exception {
        return f.json.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("data");
    }

    @Test
    void openOriginalExecutionAfterReviewAndResumeWithoutReadingBodiesOrRecalculating() throws Exception {
        String record = ROOT + "/records/SIM-101";
        mvc.perform(get(record)).andExpect(status().isOk());
        mvc.perform(get(LOGS)).andExpect(jsonPath("$.data.total").value(0));
        JsonNode original = data(mvc.perform(post(record + "/analyze").contentType("application/json")
            .content("{\"documentId\":\"A\"}")));
        String analysis = original.path("analysisId").asText();
        JsonNode row = data(mvc.perform(get(LOGS).param("keyword", "ZY1001"))
            .andExpect(header().string("Cache-Control", "no-store"))).at("/records/0");
        assertEquals("单份质控", row.path("operation").asText());
        assertEquals("成功", row.path("status").asText());
        assertEquals("SIM-101", row.path("admissionId").asText());
        assertEquals(scope.getUser(), row.path("actor").asText());
        assertTrue(row.path("durationMs").asLong(-1) >= 0);
        assertEquals(1, row.path("completed").asInt());
        assertFalse(row.has("documents"));
        String url = LOGS + "/" + row.path("executionId").asText();
        JsonNode before = data(mvc.perform(get(url)).andExpect(header().string("Cache-Control", "no-store")));
        assertEquals(row, before.path("summary"));
        assertEquals(analysis, before.at("/result/analysisId").asText());
        assertEquals(0.5, before.at("/result/deductions").asDouble());
        assertEquals(1, before.path("documents").size());
        assertEquals("A", before.at("/documents/0/documentId").asText());
        assertEquals(24, before.at("/documents/0/score/maxScore").asInt());
        assertEquals(23.5, before.at("/documents/0/score/score").asDouble());
        assertEquals(0.5, before.at("/documents/0/score/deductions").asDouble());
        assertEquals(original.at("/result/documentScores/0"), before.at("/documents/0/score"));
        JsonNode finding = before.at("/documents/0/checks").findValue("defect");
        assertEquals("缺治疗效果", finding.asText());
        assertTrue(before.toString().contains("入院前诊疗"));
        for (String sensitive : new String[]{"body", "prompt", "evidence", "explanation", "sessionId", "昨日在社区", "服药后"}) {
            assertFalse(before.toString().contains(sensitive), sensitive);
        }

        String issue = original.at("/result/issues/0/id").asText();
        mvc.perform(post(record + "/issues/" + issue + "/ignore").contentType("application/json")
            .content("{\"baseAnalysisId\":\"" + analysis + "\",\"reason\":\"合成复核\"}"))
            .andExpect(jsonPath("$.data.result.deductions").value(0));
        f.bench.analyze(scope, "SIM-101", null, sheet);
        JsonNode resumed = data(mvc.perform(get(LOGS).param("admissionId", "SIM-101").param("size", "1"))
            .andExpect(jsonPath("$.data.total").value(2))).at("/records/0");
        assertEquals("补评待评文书", resumed.path("operation").asText());
        assertEquals(4, resumed.path("completed").asInt());
        JsonNode snapshot = data(mvc.perform(get(LOGS + "/" + resumed.path("executionId").asText())));
        assertEquals(5, snapshot.at("/result/reviewed").asInt());
        assertEquals(0, snapshot.at("/result/deductions").asDouble());
        assertFalse(snapshot.toString().contains("合成复核"));
        assertEquals(before, data(mvc.perform(get(url))));
        mvc.perform(get(LOGS).param("current", "2").param("size", "1").param("keyword", "模拟患者1"))
            .andExpect(jsonPath("$.data.records[0].executionId").value(row.path("executionId").asText()));
    }

    @Test
    void onlyTheOwnerCanListOrOpenLogs() throws Exception {
        f.bench.analyze(scope, "SIM-101", "A", sheet);
        String id = f.logs.list(scope, new Filter()).getRecords().get(0).getExecutionId();
        String url = LOGS + "/" + id;
        f.user.setRoles(Collections.singletonList("ORG_ADMIN"));
        mvc.perform(get(url)).andExpect(status().isOk());
        f.user.setBbpUserId("other");
        mvc.perform(get(LOGS).param("user", scope.getUser())).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(url)).andExpect(status().isBadRequest());
        f.user.setBbpUserId(scope.getUser());
        f.user.setBbpOrgId("other");
        mvc.perform(get(LOGS).param("org", scope.getOrg())).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(url)).andExpect(status().isBadRequest());
        QcAccess.Scope other = new QcAccess.Scope("other", scope.getOrg(), scope.getUser(), "new", "R", true);
        assertThrows(BusinessException.class, () -> f.logs.get(other, id));
        assertEquals(0, f.logs.list(other, new Filter()).getTotal());
        f.user.setBbpOrgId(scope.getOrg());
        f.user.setRoles(Collections.singletonList("ORG_ANALYST"));
        mvc.perform(get(LOGS)).andExpect(status().isForbidden());
        mvc.perform(get(url)).andExpect(status().isForbidden());
        f.user.setRoles(Collections.singletonList("SYSTEM_ADMIN"));
        f.sessions.removeSession(scope.getSessionId());
        mvc.perform(get(LOGS)).andExpect(status().isBadRequest());
        mvc.perform(get(url)).andExpect(status().isBadRequest());
    }

    @Test
    void failedLogDoesNotExposeRawReaderErrorOrPublishAResult() throws Exception {
        QcReader reader = request -> { throw new IllegalStateException("private detail from reader"); };
        QcWorkbench bench = new QcWorkbench(f.source, reader, f.standard, f.access, f.store);
        assertThrows(ServiceUnavailableException.class, () -> bench.analyze(scope, "SIM-101", "A", sheet));
        f.bench.analyze(scope, "SIM-102", "A", sheet);
        JsonNode page = data(mvc.perform(get(LOGS).param("status", "失败").param("admissionId", "SIM-101")));
        assertEquals(1, page.path("total").asInt());
        String id = page.at("/records/0/executionId").asText();
        JsonNode log = data(mvc.perform(get(LOGS + "/" + id)));
        assertEquals("失败", log.at("/summary/status").asText());
        assertEquals(1, log.at("/summary/failed").asInt());
        assertEquals("文书判读失败", log.at("/documents/0/failure").asText());
        assertFalse(log.has("result"));
        assertFalse(log.toString().contains("private detail"));
        assertEquals(2, f.logs.list(scope, new Filter()).getTotal());
        assertNull(bench.detail(scope, "SIM-101").getResult());
    }

    @Test
    void failedDirectoryOnlyRetainsVerifiedTaskIdAndLogQueriesNeverReopenTheDirectory() throws Exception {
        AtomicInteger lookups = new AtomicInteger();
        QcSource source = new SimulatedQcSource() {
            @Override
            public Admission directory(QcAccess.Scope owner, String id) {
                if (lookups.incrementAndGet() == 1) return super.directory(owner, id);
                throw new ServiceUnavailableException("IPQC_DIRECTORY", "private source error");
            }
        };
        QcWorkbench bench = new QcWorkbench(source, new SimulatedQcReader(), f.standard, f.access, f.store);
        QcTasks tasks = new QcTasks(source, f.standard, bench, f.store);
        try {
            QcTasks.Task task = tasks.start(scope, Collections.singletonList("SIM-101"));
            long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (tasks.get(scope, task.getTaskId()).isRunning() && System.nanoTime() < limit) Thread.sleep(10);
            assertTrue(tasks.get(scope, task.getTaskId()).getFailed().containsKey("SIM-101"));
            assertThrows(ServiceUnavailableException.class, () -> bench.analyze(scope, "unverified", "A", sheet));
            List<Summary> entries = f.logs.list(scope, new Filter()).getRecords();
            assertNull(entries.get(0).getAdmissionId());
            assertEquals("SIM-101", entries.get(1).getAdmissionId());
            assertNull(entries.get(1).getName());
            JsonNode detail = data(mvc.perform(get(LOGS + "/" + entries.get(1).getExecutionId())));
            assertEquals("无法核对住院目录", detail.path("reason").asText());
            assertEquals(task.getTaskId(), detail.path("taskId").asText());
            assertEquals(3, lookups.get());
        } finally {
            tasks.close();
        }
    }

    @Test
    void paginationIsBoundedAndOlderHistoryRemainsAccessible() throws Exception {
        mvc.perform(get(LOGS).param("size", "101")).andExpect(status().isBadRequest());
        mvc.perform(get(LOGS).param("current", "0")).andExpect(status().isBadRequest());
        f.bench.analyze(scope, "SIM-101", "A", sheet);
        String oldest = f.logs.list(scope, new Filter()).getRecords().get(0).getExecutionId();
        for (int i = 0; i < 100; i++) {
            assertThrows(BusinessException.class, () -> f.bench.analyze(scope, "SIM-106", null, sheet));
        }
        mvc.perform(get(LOGS + "/" + oldest)).andExpect(status().isOk());
        mvc.perform(get(LOGS).param("current", "11")).andExpect(jsonPath("$.data.records[0].executionId").value(oldest));
        mvc.perform(get(LOGS).param("current", "2147483647")).andExpect(jsonPath("$.data.total").value(101))
            .andExpect(jsonPath("$.data.records").isEmpty());
        List<Summary> latest = f.logs.list(scope, new Filter()).getRecords();
        assertEquals(10, latest.size());
        Detail detail = f.logs.get(scope, latest.get(0).getExecutionId());
        assertEquals("特殊住院需另评", detail.getReason());
    }
}
