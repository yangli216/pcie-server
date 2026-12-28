package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ConflictException;
import com.regionalai.floatingball.server.common.exception.ForbiddenException;
import com.regionalai.floatingball.server.modules.inpatientqc.QcAccess.Scope;
import com.regionalai.floatingball.server.modules.inpatientqc.QcWorkbench.Detail;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.StreamUtils;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.regionalai.floatingball.server.modules.inpatientqc.InpatientQcFixture.ROOT;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class InpatientQcTest {
    InpatientQcFixture f;
    Scope scope;
    QcStandard.Sheet sheet;

    @BeforeEach
    void setup() throws Exception {
        f = new InpatientQcFixture();
        AdminContextHolder.set(f.user);
        scope = f.access.require();
        sheet = f.standard.get(scope);
    }

    @AfterEach
    void stop() { f.close(); }

    @Test
    void originalAndScopeStaySeparate() {
        assertEquals(19, sheet.items.size());
        assertEquals(65, sheet.items.stream().mapToInt(item -> item.clauses.size()).sum());
        assertEquals(8, sheet.notes.size());
        assertEquals(100, sheet.items.stream().filter(x -> x.points != null).mapToInt(x -> x.points).sum());
        assertNull(sheet.item("02").points);
        assertEquals(12, sheet.items.stream().filter(x -> x.included).count());
        assertEquals(53, sheet.items.stream().filter(x -> x.included && x.points != null).mapToInt(x -> x.points).sum());
        assertEquals(35, sheet.items.stream().flatMap(x -> x.clauses.stream()).filter(c -> c.included).count());
        assertTrue(sheet.prompt(sheet.item("13")).contains("13.10 诊断变更"));
        assertFalse(sheet.prompt(sheet.item("15")).contains("15.2 死亡病例讨论"));
    }

    @Test
    void disabledLocalAnalystAndExpiredSessionsCannotReachBusiness() {
        QcAccess off = new QcAccess(false, f.sessions);
        assertFalse(off.session().isEnabled());
        assertThrows(ForbiddenException.class, off::require);
        f.user.setAuthProvider("LOCAL");
        assertThrows(ForbiddenException.class, f.access::require);
        f.user.setAuthProvider("BBP");
        f.user.setRoles(Collections.singletonList("ORG_ANALYST"));
        assertThrows(ForbiddenException.class, f.access::require);
        f.user.setRoles(Collections.singletonList("EMR_QC_REVIEWER"));
        assertThrows(ForbiddenException.class, f.access::require);
        f.user.setRoles(java.util.Arrays.asList("EMR_QC_REVIEWER", "ORG_ANALYST"));
        assertThrows(ForbiddenException.class, f.access::require);
        f.user.setRoles(Collections.singletonList("ORG_ADMIN"));
        assertFalse(f.access.session().isCanEdit());
        assertThrows(ForbiddenException.class, f.access::editor);
        f.user.setBbpTenantId("foreign");
        assertThrows(ForbiddenException.class, f.access::require);
        f.sessions.removeSession(f.user.getAuthSessionId());
        assertThrows(BusinessException.class, f.access::require);
    }

    @Test
    void inpatientReviewerCanRunQcButCannotSaveStandardsOrChangeTenant() throws Exception {
        f.user.setRoles(Collections.singletonList("INPATIENT_QC_REVIEWER"));
        assertFalse(f.access.session().isCanEdit());
        assertThrows(ForbiddenException.class, f.access::editor);
        MockMvc mvc = f.mvc();
        mvc.perform(post(ROOT + "/records/SIM-101/analyze").contentType("application/json")
                .content("{\"documentId\":\"A\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.result.deductions").value(0.5));
        mvc.perform(put(ROOT + "/standard").contentType("application/json").content("{}"))
            .andExpect(status().isForbidden());
        f.user.setRoles(Arrays.asList("EMR_QC_REVIEWER", "INPATIENT_QC_REVIEWER"));
        assertFalse(f.access.session().isCanEdit());
        assertThrows(ForbiddenException.class, f.access::editor);
        f.user.setBbpTenantId("foreign");
        assertThrows(ForbiddenException.class, f.access::require);
    }

    @Test
    void actualRoutesUseLoginScopeNoBodyLeakAndNoImplicitScoring() throws Exception {
        MockMvc mvc = f.mvc();
        mvc.perform(get(ROOT + "/session")).andExpect(status().isOk()).andExpect(jsonPath("$.data.canEdit").value(true));
        mvc.perform(get(ROOT + "/records").param("name", "模拟患者1").param("inpatientNo", "ZY1001"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
            .andExpect(jsonPath("$.data.records[0].status").value("待质控"));
        mvc.perform(get(ROOT + "/records/SIM-101")).andExpect(jsonPath("$.data.row.record.documents[0].body").doesNotExist())
            .andExpect(jsonPath("$.data.result").doesNotExist());
        mvc.perform(get(ROOT + "/records/SIM-101/documents/A")).andExpect(jsonPath("$.data").isString());
        mvc.perform(get(ROOT + "/records/SIM-105/documents/E")).andExpect(status().isBadRequest());
        mvc.perform(get(ROOT + "/standard/image")).andExpect(content().contentType("image/jpeg"));
        mvc.perform(post(ROOT + "/records/SIM-101/analyze").contentType("application/json")
            .content("{\"documentId\":\"A\",\"score\":90}")).andExpect(jsonPath("$.data.result.deductions").value(0.5));
        f.user.setBbpOrgId("other");
        mvc.perform(get(ROOT + "/records/SIM-101").param("orgId", "SIM-ORG"))
            .andExpect(jsonPath("$.data.result").doesNotExist());
        f.user.setRoles(Collections.singletonList("ORG_ADMIN"));
        mvc.perform(put(ROOT + "/standard").contentType("application/json").content("{}")).andExpect(status().isForbidden());
    }

    private QcStandard.Edit edit() {
        QcStandard.Edit edit = new QcStandard.Edit();
        edit.itemId = "04";
        edit.baseRevision = 0;
        edit.how = "逐段比对";
        edit.supplement = "院内要求";
        return edit;
    }

    @Test
    void revisionIsOptimisticScopedAndPreviewUsesDraftWithoutSaving() {
        QcStandard.Edit edit = edit();
        QcWorkbench.Preview trial = f.bench.preview(scope, edit);
        assertTrue(trial.getPrompt().contains("院内要求"));
        assertEquals(5.5, trial.getResult().projects.get(0).remaining);
        assertTrue(f.standard.history(scope).isEmpty());
        Detail first = analyze(1);
        assertEquals(0, first.getRevision());
        assertEquals(0, first.getResult().pending);
        assertTrue(first.getResult().untested > 0);
        assertTrue(first.getResult().projects.stream().filter(p -> p.id.equals("06")).allMatch(p -> p.remaining == null));
        QcStandard.Sheet saved = f.standard.save(scope, edit);
        assertEquals(1, saved.revision);
        assertTrue(f.standard.get(scope).prompt(saved.item("04")).contains("逐段比对"));
        assertEquals(sheet.item("04").how, saved.item("04").defaultHow);
        assertThrows(ConflictException.class, () -> f.standard.save(scope, edit));
        assertTrue(f.bench.detail(scope, "SIM-101").getRow().isOutdated());
        assertThrows(ConflictException.class, () -> f.bench.analyze(scope, "SIM-101", "A", saved));
        assertEquals(1, f.bench.analyze(scope, "SIM-101", null, saved).getRevision());
        f.user.setBbpOrgId("other");
        assertEquals(0, f.standard.get(f.access.require()).revision);
        edit.baseRevision = 1;
        edit.how = sheet.item("04").how;
        edit.supplement = "";
        assertEquals(2, f.standard.save(scope, edit).revision);
        assertEquals(2, f.standard.history(scope).size());
        assertEquals("", f.standard.get(scope).item("04").supplement);
    }

    @Test
    void workbenchPaginatesAfterLocalFiltersAndVisitsWithoutReadingBodies() {
        QcWorkbench.Filter filter = new QcWorkbench.Filter();
        filter.setCurrent(2);
        filter.setSize(3);
        PageResponse<QcWorkbench.Row> second = f.bench.list(scope, filter);
        assertEquals(12, second.getTotal());
        assertEquals(3, second.getRecords().size());
        assertTrue(second.getRecords().stream().flatMap(row -> row.getRecord().getDocuments().stream())
            .noneMatch(QcSource.Document::readable));
        filter.setStage("在院");
        filter.setStatus("待质控");
        filter.setSize(1);
        PageResponse<QcWorkbench.Row> inHospital = f.bench.list(scope, filter);
        assertEquals(2, inHospital.getTotal());
        assertEquals(1, inHospital.getRecords().size());
        f.bench.analyze(scope, "SIM-105", "A", sheet);
        assertEquals(1, f.bench.list(scope, filter).getTotal());
        assertTrue(f.bench.list(scope, filter).getRecords().isEmpty());
        filter.setCurrent(1);
        filter.setStatus("部分质控");
        assertEquals("SIM-105", f.bench.list(scope, filter).getRecords().get(0).getRecord().getAdmissionId());
        filter.setName("患者");
        assertEquals(0, f.bench.list(scope, filter).getTotal(), "姓名使用前缀匹配");
    }

    @Test
    void changedDeletedOrReplacedDocumentsCannotReuseChecksOrReviewDecisions() {
        QcSource.Admission base = f.source.get(scope, "SIM-101");
        List<QcSource.Admission> data = new ArrayList<>(Collections.singletonList(base));
        QcSource changing = new QcSource() {
            @Override
            public PageResponse<Admission> page(QcAccess.Scope s, Search query) {
                return new PageResponse<>(1, 10, data.size(), data);
            }

            @Override
            public Admission directory(QcAccess.Scope s, String id) {
                return data.get(0).metadata();
            }

            @Override
            public Admission load(QcAccess.Scope s, Admission directory) {
                return data.get(0);
            }
        };
        QcWorkbench bench = new QcWorkbench(changing, new SimulatedQcReader(), f.standard, f.access, f.store);
        Detail original = bench.analyze(scope, "SIM-101", "A", sheet);
        QcWorkbench.Review input = new QcWorkbench.Review();
        input.baseAnalysisId = original.getAnalysisId();
        input.reason = "合成复核";
        List<QcSource.Document> docs = new ArrayList<>(base.getDocuments());
        QcSource.Document a = docs.get(0);
        docs.set(0, a.withBody(a.getBody() + "服药后咳嗽无明显缓解"));
        assertEquals(a.metadata(), docs.get(0).metadata(), "目录未变，只有正文被修订");
        data.set(0, base.withDocuments(new ArrayList<>(docs)));
        assertThrows(ConflictException.class, () -> bench.review(scope, "SIM-101",
            original.getResult().issues.get(0).id, "ignore", input));
        assertEquals(0, bench.analyze(scope,"SIM-101",null,sheet).getResult().deductions);
        docs.remove(0);
        data.set(0, base.withDocuments(new ArrayList<>(docs)));
        Detail deleted = bench.detail(scope, "SIM-101");
        assertEquals(4, deleted.getRow().getExpected());
        assertEquals(0, deleted.getRow().getReviewed());
        assertNull(deleted.getResult());
        docs.add(new QcSource.Document("A2", a.getType(), a.getTime(), a.getState(), a.getBody()));
        data.set(0, base.withDocuments(docs));
        assertEquals(0, bench.list(scope, new QcWorkbench.Filter()).getRecords().get(0).getReviewed());
        assertTrue(bench.detail(scope, "SIM-101").getChecks().isEmpty());
    }

    @Test
    void sameStayCannotEnterTwoReadersAndFailureReleasesTheLock() {
        java.util.concurrent.atomic.AtomicReference<QcWorkbench> running = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean first = new java.util.concurrent.atomic.AtomicBoolean(true);
        QcReader reader = request -> {
            if (first.getAndSet(false)) {
                assertThrows(BusinessException.class, () -> running.get().analyze(scope, "SIM-101", "A", sheet));
                throw new BusinessException("模拟异常");
            }
            return new SimulatedQcReader().read(request);
        };
        QcWorkbench bench = new QcWorkbench(f.source, reader, f.standard, f.access, f.store);
        running.set(bench);
        assertThrows(BusinessException.class, () -> bench.analyze(scope, "SIM-101", "A", sheet));
        assertEquals(1, bench.analyze(scope, "SIM-101", "A", sheet).getRow().getReviewed());
    }

    @Test
    void completePartialAndReorderedChecksAssignTheSameDeduction() {
        f.bench.analyze(scope, "SIM-102", "D2", sheet);
        for (String id : new String[]{null, "A", "D2", null}) {
            Detail result = f.bench.analyze(scope, "SIM-102", id, sheet);
            assertEquals(2, result.getResult().deductions);
            assertEquals(2, result.getResult().projects.stream().filter(project -> "10".equals(project.id))
                .findFirst().get().deduction);
        }
    }

    @Test
    void retryOnlyRunsTheFailedDocumentAndRetainsOtherChecks() throws Exception {
        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicBoolean failOnce = new java.util.concurrent.atomic.AtomicBoolean(true);
        QcReader reader = request -> {
            String doc = request.getTarget().getId();
            boolean fail = "D2".equals(doc) && failOnce.getAndSet(false);
            requests.add(doc);
            if (fail) throw new IllegalStateException("合成判读异常");
            return new SimulatedQcReader().read(request);
        };
        QcWorkbench bench = new QcWorkbench(f.source, reader, f.standard, f.access, f.store);
        QcTasks tasks = new QcTasks(f.source, f.standard, bench, f.store);
        try {
            String id = "SIM-101";
            QcTasks.Task task = tasks.start(scope, Collections.singletonList(id));
            long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (tasks.get(scope, task.getTaskId()).isRunning() && System.nanoTime() < limit) Thread.sleep(10);
            assertTrue(tasks.get(scope, task.getTaskId()).getFailed().containsKey(id));
            Detail partial = bench.detail(scope, id);
            assertEquals(Collections.singleton("D2"), partial.getFailedDocumentIds());
            assertEquals(4, partial.getRow().getReviewed());
            assertTrue(partial.getRow().isCanResume());
            QcExecutionLogs.Summary log = f.logs.list(scope, new QcExecutionLogs.Filter()).getRecords().get(0);
            assertEquals("部分成功", log.getStatus());
            assertEquals(4, log.getCompleted());
            assertEquals(1, log.getFailed());
            QcExecutionLogs.Detail logged = f.logs.get(scope, log.getExecutionId());
            assertEquals(task.getTaskId(), logged.getTaskId());
            assertTrue(logged.getDocuments().stream().anyMatch(d -> "D2".equals(d.getDocumentId()) && d.getFailure() != null));
            requests.clear();
            Detail completed = bench.analyze(scope, id, null, sheet);
            assertEquals(Collections.singletonList("D2"), requests);
            assertTrue(completed.getFailedDocumentIds().isEmpty());
            assertEquals(5, completed.getRow().getReviewed());
            QcExecutionLogs.Summary retry = f.logs.list(scope, new QcExecutionLogs.Filter()).getRecords().get(0);
            assertEquals("成功", retry.getStatus());
            assertEquals(1, retry.getCompleted());
            assertEquals("D2", f.logs.get(scope, retry.getExecutionId()).getDocuments().get(0).getDocumentId());
            assertEquals(4, f.logs.get(scope, log.getExecutionId()).getResult().getReviewed());
        } finally {
            tasks.close();
        }
    }

    private Detail analyze(int number) {
        return f.bench.analyze(scope, "SIM-" + (100 + number), null, sheet);
    }

    private Detail review(Detail detail, int index, String action, String reason) {
        QcWorkbench.Review body = new QcWorkbench.Review();
        body.baseAnalysisId = detail.getAnalysisId();
        body.reason = reason;
        return f.bench.review(scope, detail.getRow().getRecord().getAdmissionId(),
            detail.getResult().issues.get(index).id, action, body);
    }

    @Test
    void partialReviewDeduplicatesOneEventAndKeepsEvidence() {
        Detail part = f.bench.analyze(scope, "SIM-102", "A", sheet);
        assertEquals("部分质控", part.getRow().getStatus());
        Detail all = analyze(2);
        assertEquals("已质控", all.getRow().getStatus());
        assertEquals(2, all.getResult().deductions);
        assertEquals(2, all.getResult().issues.get(0).evidence.size());
        assertEquals(4.0, all.getResult().documentScores.stream().mapToDouble(d -> d.deductions).sum());
        assertEquals(1, all.getResult().projects.stream().filter(p -> "13".equals(p.id)).count());
        assertThrows(BusinessException.class, () -> review(all, 0, "ignore", "  "));
        Detail ignored = review(all, 0, "ignore", "合成复核");
        assertEquals(0, ignored.getResult().deductions);
        assertThrows(ConflictException.class, () -> review(all, 0, "ignore", "过期"));
        assertEquals(2, review(ignored, 0, "restore", null).getResult().deductions);
    }

    @Test
    void fillingMissingDocumentsPreservesReviewUntilExplicitFullRerun() {
        Detail part = f.bench.analyze(scope, "SIM-101", "A", sheet);
        review(part, 0, "ignore", "合成复核");
        Detail completed = analyze(1);
        assertEquals(0, completed.getResult().deductions);
        assertTrue(completed.getResult().issues.get(0).ignored);
        assertEquals(5, completed.getRow().getReviewed());
        assertEquals(0.5, analyze(1).getResult().deductions);
    }

    @Test
    void vetoAndDiscretionaryNeverAutoDeductAndTwoConfirmationsCountOnce() {
        Detail record = analyze(3);
        assertEquals(0, record.getResult().deductions);
        Detail first = review(record, 0, "confirm", "复核1");
        Detail both = review(first, 1, "confirm", "复核2");
        assertEquals(10, both.getResult().deductions);
        assertTrue(both.getResult().documentScores.stream().anyMatch(d -> d.confirmedVeto));
        assertEquals(0.0, both.getResult().documentScores.stream().mapToDouble(d -> d.deductions).sum());
        Detail second = review(both, 0, "restore", "");
        assertEquals(10, second.getResult().deductions);
        assertEquals(0, review(second, 1, "restore", "").getResult().deductions);
        Detail range = analyze(9);
        assertTrue(range.getResult().issues.get(0).discretionary);
        assertThrows(BusinessException.class, () -> review(range, 0, "confirm", "无权"));
        assertEquals(0, range.getResult().deductions);
    }

    @Test
    void missingIncompleteAndUnknownTimeNeverBecomeLateOrFullCredit() {
        Detail partial = analyze(4);
        assertEquals(0, partial.getResult().deductions);
        assertTrue(partial.getResult().projects.stream().filter(p -> p.id.equals("04")).allMatch(p -> p.remaining == null));
        assertEquals(5, analyze(7).getResult().timingDeduction);
        assertEquals("部分质控", analyze(8).getRow().getStatus());
        assertThrows(BusinessException.class, () -> analyze(6));
        assertThrows(BusinessException.class, () -> f.bench.analyze(scope, "SIM-101", "R", sheet));
        QcWorkbench.Filter filter = new QcWorkbench.Filter();
        filter.setFrom("2020-01-01");
        filter.setTo("2021-01-01");
        assertThrows(BusinessException.class, () -> f.bench.list(scope, filter));
    }

    @Test
    void forgedEvidenceAndUnknownClauseAreRejected() {
        for (String clause : Arrays.asList("04.3", "04.99", "15.2")) {
            QcScoring.Check check = new QcScoring.Check("A", clause, "发现问题", "捏造原句", "", "",
                QcScoring.Defect.TREATMENT_EFFECT, "e", 1, null);
            assertThrows(BusinessException.class, () -> QcScoring.calculate(sheet, f.source.get(scope, "SIM-101"),
                Collections.singletonList(check), Collections.emptyMap()));
        }
    }

    @Test
    void taskBoundsOwnerAndFailureIsolation() throws Exception {
        assertThrows(BusinessException.class, () -> f.tasks.start(scope, Arrays.asList("SIM-105", "SIM-101")));
        assertThrows(BusinessException.class, () -> f.tasks.start(scope, Collections.nCopies(51, "SIM-101")));
        QcTasks.Task task = f.tasks.start(scope, Arrays.asList("SIM-101", "SIM-106"));
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (f.tasks.get(scope, "latest").isRunning() && System.nanoTime() < limit) Thread.sleep(10);
        QcTasks.Task done = f.tasks.get(scope, task.getTaskId());
        assertFalse(done.isRunning());
        assertEquals(2, done.getFinished());
        assertEquals(Arrays.asList("SIM-101", "SIM-106"), task.getAdmissionIds());
        assertEquals(task.getAdmissionIds(), done.getAdmissionIds());
        assertEquals(Collections.singleton("SIM-106"), done.getFailed().keySet());
        List<QcExecutionLogs.Summary> entries = f.logs.list(scope, new QcExecutionLogs.Filter()).getRecords();
        assertEquals(2, entries.size());
        assertEquals("失败", entries.get(0).getStatus());
        assertEquals("成功", entries.get(1).getStatus());
        for (QcExecutionLogs.Summary entry : entries) {
            assertTrue(entry.isBatch());
            assertEquals(task.getTaskId(), f.logs.get(scope, entry.getExecutionId()).getTaskId());
        }
        f.user.setBbpUserId("other");
        assertThrows(BusinessException.class, () -> f.tasks.get(f.access.require(), task.getTaskId()));
    }

    @Test
    void threeSchemaBaselinesHaveTheSameRevisionKeyAndAuditColumns() throws Exception {
        for (String db : Arrays.asList("oracle", "gaussdb", "gbase-postgresql")) {
            try (InputStream in = new ClassPathResource("sql/" + db + "/init.sql").getInputStream()) {
                String sql = StreamUtils.copyToString(in, StandardCharsets.UTF_8);
                int start = sql.indexOf("CREATE TABLE c_ai_ipqc_revision (");
                assertTrue(start >= 0);
                String ddl = sql.substring(start, sql.indexOf(");", start));
                assertTrue(ddl.contains("PRIMARY KEY (tenant_id, org_id, edition, revision)"));
                for (String field : Arrays.asList("item_id", "check_text", "supplement", "editor_id", "edited_at")) {
                    assertTrue(ddl.contains(field + " "));
                    assertTrue(sql.contains("COMMENT ON COLUMN c_ai_ipqc_revision." + field));
                }
            }
        }
    }
}
