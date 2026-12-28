package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.modules.inpatientqc.QcScoring.Check;
import com.regionalai.floatingball.server.modules.inpatientqc.QcScoring.Defect;
import com.regionalai.floatingball.server.modules.inpatientqc.QcScoring.DocumentScore;
import com.regionalai.floatingball.server.modules.inpatientqc.QcWorkbench.Detail;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class InpatientQcDocumentScoreTest {
    private InpatientQcFixture f;
    private QcAccess.Scope scope;
    private QcStandard.Sheet sheet;
    private static final String STAY = "SIM-101";

    @BeforeEach
    void open() throws Exception {
        f = new InpatientQcFixture();
        AdminContextHolder.set(f.user);
        scope = f.access.require();
        sheet = f.standard.get(scope);
    }

    @AfterEach
    void close() { f.close(); }

    private DocumentScore score(Detail detail, String id) {
        return detail.getResult().documentScores.stream().filter(s -> s.documentId.equals(id)).findFirst().orElseThrow(AssertionError::new);
    }

    @Test
    void independentDailyScoresShareOnlyAdmissionDeduplicationAndReview() {
        List<String> requests = new ArrayList<>();
        QcReader reader = request -> {
            QcSource.Document doc = request.getTarget();
            requests.add(doc.getId());
            List<Check> checks = new ArrayList<>();
            for (QcStandard.Item item : request.getItems()) {
                for (QcStandard.Clause clause : item.clauses) {
                    if (!clause.included) continue;
                    Defect defect = null;
                    if ("13.1".equals(clause.key)) defect = Defect.COURSE_FORMAT;
                    if ("13.2".equals(clause.key) && "D2".equals(doc.getId()) && Collections.frequency(requests, "D2") == 1) {
                        defect = Defect.COURSE_INTERVAL;
                    }
                    checks.add(new Check(doc.getId(), clause.key, defect == null ? "有记录" : "发现问题",
                        doc.getBody(), "合成", null, defect, defect == null ? null : "event-1", defect == null ? 0 : 1, null));
                }
            }
            return checks;
        };
        QcWorkbench workbench = new QcWorkbench(f.source, reader, f.standard, f.access, f.store);
        Detail single = workbench.analyze(scope, STAY, "D2", sheet);
        assertEquals(1, single.getResult().documentScores.size());
        assertEquals(15.0, score(single, "D2").score);

        Detail all = workbench.analyze(scope, STAY, null, sheet);
        assertEquals(5, requests.size());
        assertEquals(5, all.getResult().documentScores.size());
        assertEquals(24, score(all, "A").maxScore);
        assertEquals(6, score(all, "F").maxScore);
        assertEquals(5, score(all, "E").maxScore);
        assertEquals(18, score(all, "D1").maxScore);
        assertEquals(18, score(all, "D2").maxScore);
        assertEquals(17.0, score(all, "D1").score);
        assertEquals(15.0, score(all, "D2").score);
        assertEquals(17.0, score(all, "D1").projects.get(0).remaining);
        assertEquals(15.0, score(all, "D2").projects.get(0).remaining);
        assertEquals(1, score(all, "D1").unresolved);
        assertEquals(2, score(all, "D2").unresolved);
        assertFalse(score(all, "D2").provisional);
        assertEquals(3.0, all.getResult().deductions);
        assertEquals(2, all.getResult().unresolved);
        assertEquals(1, all.getResult().projects.stream().filter(p -> p.id.equals("13")).count());
        assertEquals(15.0, all.getResult().projects.stream().filter(p -> p.id.equals("13")).findFirst().get().remaining);

        QcWorkbench.Review review = new QcWorkbench.Review();
        review.baseAnalysisId = all.getAnalysisId();
        review.reason = "复核同一事件";
        String shared = "COURSE_FORMAT-event-1";
        Detail ignored = workbench.review(scope, STAY, shared, "ignore", review);
        assertEquals(18.0, score(ignored, "D1").score);
        assertEquals(16.0, score(ignored, "D2").score);
        assertEquals(2.0, ignored.getResult().deductions);
        review.baseAnalysisId = ignored.getAnalysisId();
        Detail restored = workbench.review(scope, STAY, shared, "restore", review);
        assertEquals(17.0, score(restored, "D1").score);
        assertEquals(15.0, score(restored, "D2").score);
        assertEquals(5, requests.size());

        Detail replaced = workbench.analyze(scope, STAY, "D2", sheet);
        assertEquals(6, requests.size());
        assertEquals(17.0, score(replaced, "D2").score);
        assertEquals(17.0, score(replaced, "D1").score);
        assertEquals(1.0, replaced.getResult().deductions);
        assertEquals(17.0, score(workbench.detail(scope, STAY), "D2").score);
    }

    @Test
    void neverAwardPointsForUnverifiedEvidenceAndKeepFractionalDeductions() {
        Detail result = f.bench.analyze(scope, STAY, null, sheet);
        assertEquals(23.5, score(result, "A").score);
        assertTrue(score(result, "A").provisional);
        assertNull(score(result, "D1").score);
        assertTrue(score(result, "D1").untested > 0);
        assertTrue(result.getResult().documentScores.stream().noneMatch(d -> d.documentId.equals("R")));
        Detail partial = f.bench.analyze(scope, "SIM-104", "A", sheet);
        assertTrue(score(partial, "A").pending > 0);
        assertNull(score(partial, "A").score);
    }

    @Test
    void rawDeductionsStayVisibleWhenScoreReachesZero() {
        QcSource.Admission record = f.source.get(scope, STAY);
        Check check = new Check("A", "04.3", "发现问题", "主诉", "合成", null, Defect.TREATMENT_EFFECT, "visit", 14, null);
        DocumentScore score = QcScoring.calculate(sheet, record, Collections.singletonList(check),
            Collections.emptyMap()).documentScores.get(0);
        assertEquals(6, score.maxScore);
        assertEquals(7.0, score.deductions);
        assertEquals(0.0, score.score);
        assertTrue(score.provisional);
    }
}
