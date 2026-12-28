package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.common.db.DatabaseDialect;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ConflictException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.modules.inpatientqc.QcAccess.Scope;
import com.regionalai.floatingball.server.modules.inpatientqc.QcTasks.Task;
import com.regionalai.floatingball.server.modules.inpatientqc.QcWorkbench.Detail;
import com.regionalai.floatingball.server.modules.inpatientqc.QcWorkbench.Review;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class InpatientQcPersistenceTest {
    private static final String STAY = "SIM-101";
    private final QcDatabaseFake database = new QcDatabaseFake();
    private InpatientQcFixture f;
    private Scope scope;

    @BeforeEach
    void open() throws Exception {
        f = new InpatientQcFixture(database);
        AdminContextHolder.set(f.user);
        scope = f.access.require();
    }

    @AfterEach
    void close() { f.close(); }

    private void restart() throws Exception {
        close();
        open();
    }

    private Task waitFor(Task task) throws InterruptedException {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (task.isRunning() && System.nanoTime() < limit) {
            Thread.sleep(10);
            task = f.tasks.get(scope, task.getTaskId());
        }
        assertFalse(task.isRunning());
        return task;
    }

    private Detail analyze() {
        return f.bench.analyze(scope, STAY, "A", f.standard.get(scope));
    }

    private Detail ignore(Detail previous) {
        Review request = new Review();
        request.baseAnalysisId = previous.getAnalysisId();
        request.reason = "合成复核说明";
        return f.bench.review(scope, STAY, previous.getResult().issues.get(0).id, "ignore", request);
    }

    @Test
    void legacySnapshotReconstructsScoresWithTheOriginalRevisionWithoutWriting() throws Exception {
        Detail original = analyze();
        Map<String, Object> row = database.rows("result").get(0);
        ObjectNode snapshot = (ObjectNode) f.json.readTree(database.aes.decrypt((String) row.get("result_data")));
        assertNotNull(((ObjectNode) snapshot.path("result")).remove("documentScores"));
        // A different historical point budget must still be honored on read.
        for (com.fasterxml.jackson.databind.JsonNode item : snapshot.at("/sheet/items")) {
            if ("04".equals(item.path("id").asText())) ((ObjectNode) item).put("points", 5);
        }
        String old = database.aes.encrypt(snapshot.toString());
        row.put("result_data", old);
        restart();
        Detail recovered = f.bench.detail(scope, STAY);
        assertEquals(original.getAnalysisId(), recovered.getAnalysisId());
        assertEquals(1, recovered.getResult().documentScores.size());
        assertEquals(23, recovered.getResult().documentScores.get(0).maxScore);
        assertEquals(22.5, recovered.getResult().documentScores.get(0).score);
        assertEquals(1, database.rows("result").size());
        assertEquals(old, database.rows("result").get(0).get("result_data"));
    }

    @Test
    void reopeningRestoresLatestReviewOriginalExecutionAndProtectedEvidence() throws Exception {
        Detail first = analyze();
        String execution = f.logs.list(scope, new QcExecutionLogs.Filter()).getRecords().get(0).getExecutionId();
        restart();
        Detail reviewed = ignore(f.bench.detail(scope, STAY));
        restart();
        Detail restored = f.bench.detail(scope, STAY);
        assertEquals(reviewed.getAnalysisId(), restored.getAnalysisId());
        assertEquals(24.0, restored.getResult().documentScores.get(0).score);
        assertEquals(23.5, f.logs.get(scope, execution).getDocuments().get(0).getScore().score);
        assertNotEquals(first.getAnalysisId(), restored.getAnalysisId());
        assertEquals(first.getChecks(), restored.getChecks());
        assertEquals(0, restored.getResult().deductions);
        assertTrue(restored.getResult().issues.get(0).ignored);
        assertEquals(2, restored.getHistory().size());
        assertEquals("合成复核说明", restored.getHistory().get(0).getReason());
        assertEquals(scope.getUser(), restored.getHistory().get(0).getActor());
        assertEquals(first.getAnalysisId(), f.logs.get(scope, execution).getResult().getAnalysisId());
        assertEquals(0.5, f.logs.get(scope, execution).getResult().getDeductions());
        assertEquals(2, database.rows("result").size());
        assertEquals(first.getAnalysisId(), database.rows("review_log").get(0).get("previous_id"));
        assertEquals("ignore", database.rows("review_log").get(0).get("action_code"));
        assertEquals(1, database.rows("execution").size());
        for (String table : Arrays.asList("result", "review_log", "execution")) {
            String raw = database.rows(table).toString();
            for (String privateText : Arrays.asList("合成复核说明", "模拟患者1", "ZY1001", "昨日在社区", scope.getSessionId())) {
                assertFalse(raw.contains(privateText), table);
            }
        }
        String snapshot = database.aes.decrypt((String) database.rows("result").get(0).get("result_data"));
        assertTrue(snapshot.contains("合成复核说明"));
        for (String key : Arrays.asList("\"body\"", "\"clinicalContext\"", "\"patientId\"", scope.getSessionId())) {
            assertFalse(snapshot.contains(key));
        }
        assertThrows(ConflictException.class, () -> ignore(first));
    }

    @Test
    void rollbackOfPublicationDoesNotErasePriorResultOrFalselyReportSuccess() throws Exception {
        Detail first = analyze();
        database.failNext = "review_log";
        assertEquals("IPQC_STORAGE", assertThrows(ServiceUnavailableException.class, () -> ignore(first)).getCode());
        assertEquals(first.getAnalysisId(), f.bench.detail(scope, STAY).getAnalysisId());
        database.failNext = "execution";
        Task task = waitFor(f.tasks.start(scope, Collections.singletonList(STAY)));
        assertEquals("failed", task.getStatus());
        assertEquals(1, task.getFinished());
        restart();
        assertEquals(task, f.tasks.get(scope, "latest"));
        assertEquals(first.getAnalysisId(), f.bench.detail(scope, STAY).getAnalysisId());
        assertEquals(1, database.rows("result").size());
        assertEquals(1, database.rows("review_log").size());
        assertEquals(2, database.rows("execution").size());
        assertEquals("失败", database.rows("execution").get(0).get("status"));
        assertNull(database.rows("execution").get(0).get("analysis_id"));
        assertEquals("completed", waitFor(f.tasks.start(scope, new ArrayList<>(task.getFailed().keySet()))).getStatus());
        assertEquals(task, f.tasks.get(scope, task.getTaskId()));
    }

    @Test
    void concurrentPublisherCannotReplaceAWinnerWithTheSameBaseVersion() {
        // A second workbench finishes after this one has loaded the base and before it publishes.
        QcReader reader = request -> {
            analyze();
            return new SimulatedQcReader().read(request);
        };
        QcWorkbench competitor = new QcWorkbench(f.source, reader, f.standard, f.access, f.store);
        ConflictException conflict = assertThrows(ConflictException.class,
            () -> competitor.analyze(scope, STAY, "A", f.standard.get(scope)));
        assertEquals("IPQC_STALE", conflict.getCode());
        assertEquals(1, database.rows("result").size());
        assertEquals(1, database.rows("review_log").size());
        assertEquals(2, database.rows("execution").size());
        assertEquals("失败", database.rows("execution").get(0).get("status"));
    }

    @Test
    void restartInterruptsPendingAdmissionsAndRetainsFinishedProgressAndOldTask() throws Exception {
        List<String> selected = Arrays.asList(STAY, "SIM-102");
        QcStandard.Sheet sheet = f.standard.get(scope);
        Task task = new Task("running-task", selected, 0, 0, Collections.emptyMap(), "queued");
        f.store.createTask(scope, task, sheet.revision);
        assertThrows(BusinessException.class, () -> f.tasks.start(scope, selected));
        f.store.markRunning(scope, task.getTaskId());
        f.bench.analyze(scope, STAY, null, sheet, f.tasks.get(scope, task.getTaskId()));
        assertTrue(f.tasks.get(scope, "latest").isRunning());
        assertFalse(database.rows("task").toString().contains(STAY));
        assertFalse(database.rows("task").toString().contains(scope.getSessionId()));
        database.store(new QcAccess(true, false, f.sessions, null), f.json).recover();
        assertTrue(f.tasks.get(scope, "latest").isRunning());
        restart();
        Task interrupted = f.tasks.get(scope, "latest");
        assertEquals("interrupted", interrupted.getStatus());
        assertFalse(interrupted.isRunning());
        assertEquals(1, interrupted.getFinished());
        assertEquals(selected, interrupted.getAdmissionIds());
        assertEquals(2, f.json.valueToTree(interrupted).path("total").asInt());
        assertEquals("SIM-102", f.json.valueToTree(interrupted).path("admissionIds").path(1).asText());
        assertEquals(Collections.singleton("SIM-102"), interrupted.getFailed().keySet());
        assertEquals(1, database.rows("execution").size());
        Task retry = waitFor(f.tasks.start(scope, new ArrayList<>(interrupted.getFailed().keySet())));
        restart();
        assertEquals(retry, f.tasks.get(scope, "latest"));
        assertEquals(Collections.singletonList("SIM-102"), retry.getAdmissionIds());
        assertEquals("completed", retry.getStatus());
        assertEquals(interrupted, f.tasks.get(scope, task.getTaskId()));
        assertEquals(2, database.rows("execution").size());
        assertEquals(2, database.rows("task").size());
        assertEquals(2, database.rows("result").size());
    }

    @Test
    void disabledModeDoesNotRecoverAndOtherModesTenantsAndUsersCannotReadPrivateData() throws Exception {
        database.commands.clear();
        database.store(new QcAccess(false, f.sessions), f.json).recover();
        assertTrue(database.commands.isEmpty());
        Task task = waitFor(f.tasks.start(scope, Collections.singletonList(STAY)));
        Scope colleague = new Scope(scope.getTenant(), scope.getOrg(), "colleague", scope.getSessionId(), "R", false);
        Scope otherOrg = new Scope(scope.getTenant(), "other", scope.getUser(), scope.getSessionId(), "R", true);
        Scope otherTenant = new Scope("other", scope.getOrg(), scope.getUser(), scope.getSessionId(), "R", true);
        assertNotNull(f.store.latest(colleague, STAY));
        assertNull(f.store.latest(otherTenant, STAY));
        assertNull(f.store.latest(otherOrg, STAY));
        for (Scope outsider : Arrays.asList(colleague, otherOrg, otherTenant)) {
            assertNull(f.tasks.get(outsider, "latest"));
            assertThrows(BusinessException.class, () -> f.tasks.get(outsider, task.getTaskId()));
            assertEquals(0, f.logs.list(outsider, new QcExecutionLogs.Filter()).getTotal());
        }
        QcStore live = database.store(new QcAccess(true, false, f.sessions, null), f.json);
        assertNull(live.latest(scope, STAY));
        assertNull(live.task(scope, "latest"));
        assertEquals(0, live.executions(scope, new QcExecutionLogs.Filter()).getTotal());
        database.rows("result").get(0).put("result_data", "invalid");
        assertEquals("IPQC_STORAGE", assertThrows(ServiceUnavailableException.class, () -> f.bench.detail(scope, STAY)).getCode());
    }

    @Test
    void unavailableSchemaDoesNotStopStartupAndRecoveryRunsOnlyOnceAfterAvailabilityReturns() throws Exception {
        Task pending = new Task("queued-task", Collections.singletonList(STAY), 0, 0, Collections.emptyMap(), "queued");
        f.store.createTask(scope, pending, 1);
        database.offline = true;
        restart();
        ServiceUnavailableException error = assertThrows(ServiceUnavailableException.class, () -> f.tasks.get(scope, "latest"));
        assertEquals("IPQC_STORAGE", error.getCode());
        database.offline = false;
        assertEquals("interrupted", f.tasks.get(scope, "latest").getStatus());
        Task next = new Task("next-task", Collections.singletonList(STAY), 0, 0, Collections.emptyMap(), "queued");
        f.store.createTask(scope, next, 1);
        assertTrue(f.tasks.get(scope, "latest").isRunning());
    }

    @Test
    void listReadsOnlyLatestCoverageInOneStatementForThePage() {
        Detail original = analyze();
        assertEquals(1, original.getRow().getIssues());
        ignore(original);
        database.commands.clear();
        List<QcWorkbench.Row> rows = f.bench.list(scope, new QcWorkbench.Filter()).getRecords();
        assertTrue(rows.size() > 1);
        QcWorkbench.Row row = rows.stream().filter(x -> STAY.equals(x.getRecord().getAdmissionId())).findFirst().get();
        assertEquals(1, row.getReviewed());
        assertEquals(0, row.getIssues());
        assertEquals(1, database.commands.size());
        assertTrue(database.commands.get(0).contains("PARTITION BY admission_id ORDER BY version_no DESC"));
        assertFalse(database.commands.get(0).contains("result_data"));
    }

    @Test
    void dialectQueriesBindScopeAndUseSupportedRowLimits() throws Exception {
        for (DatabaseDialect.Kind kind : DatabaseDialect.Kind.values()) {
            database.dialect = kind;
            database.commands.clear();
            restart();
            analyze();
            f.bench.detail(scope, STAY);
            f.tasks.get(scope, "latest");
            f.logs.list(scope, new QcExecutionLogs.Filter());
            String sql = String.join("\n", database.commands);
            assertTrue(sql.contains(kind == DatabaseDialect.Kind.ORACLE ? "FETCH FIRST 1 ROWS ONLY" : "LIMIT 1"));
            assertTrue(sql.contains(kind == DatabaseDialect.Kind.ORACLE ? "FETCH FIRST 100 ROWS ONLY" : "LIMIT 100"));
            assertTrue(sql.contains("ROW_NUMBER() OVER ( ORDER BY created_at DESC,execution_id DESC)"));
            assertFalse(sql.contains(scope.getUser()));
            assertFalse(sql.contains(STAY));
            for (String statement : database.commands) {
                if (statement.startsWith("SELECT") && !statement.endsWith("WHERE 1=0")) {
                    assertTrue(statement.contains("tenant_id=:tenant_id AND org_id=:org_id AND source_mode=:source_mode"));
                }
            }
        }
    }
}
