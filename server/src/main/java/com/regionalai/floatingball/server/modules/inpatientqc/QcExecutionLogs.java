package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.modules.inpatientqc.QcAccess.Scope;
import com.regionalai.floatingball.server.modules.inpatientqc.QcScoring.Check;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Admission;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Document;
import lombok.Data;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Keep terminal snapshots separate from the replaceable clinical result. */
@Service
class QcExecutionLogs {
    private static final int LIMIT = 100;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final QcStore store;

    QcExecutionLogs(QcStore store) {
        this.store = store;
    }

    @Data
    public static class Filter {
        private String admissionId, keyword, status;
        private int current = 1, size = 10;

        boolean matches(Summary row) {
            if (StringUtils.hasText(admissionId) && !admissionId.equals(row.admissionId)) return false;
            if (StringUtils.hasText(status) && !status.equals(row.status)) return false;
            if (!StringUtils.hasText(keyword)) return true;
            String text = keyword.trim();
            return (row.name != null && row.name.contains(text))
                || (row.inpatientNo != null && row.inpatientNo.contains(text));
        }
    }

    @Value
    @lombok.Builder
    @lombok.extern.jackson.Jacksonized
    static class Summary {
        String executionId, admissionId, name, inpatientNo, operation;
        boolean batch;
        String actor, startedAt;
        long durationMs;
        int revision;
        String status;
        int completed, failed;
    }

    @Value
    @lombok.Builder
    @lombok.extern.jackson.Jacksonized
    static class Detail {
        Summary summary;
        String taskId, reason;
        List<DocumentLog> documents;
        Outcome result;
    }

    @Value
    @lombok.Builder
    @lombok.extern.jackson.Jacksonized
    static class Outcome {
        String analysisId;
        int reviewed, expected, unresolved, pending, untested;
        double deductions;
    }

    @Value
    @lombok.Builder
    @lombok.extern.jackson.Jacksonized
    static class DocumentLog {
        String documentId, type, time, state, failure;
        List<ClauseLog> checks;
        QcScoring.DocumentScore score;
    }

    @Value
    @lombok.Builder
    @lombok.extern.jackson.Jacksonized
    static class ClauseLog {
        String clause, label, verdict, defect;
    }

    /** Local to one execution. Never retain requests, evidence, exceptions or session objects. */
    static final class Attempt {
        private final String startedAt = LocalDateTime.now().format(TIME);
        private final long started = System.nanoTime();
        private final Map<Document, String> documents = new LinkedHashMap<>();
        private String admissionId, name, inpatientNo;
        String operation;
        String failure;

        Attempt(boolean single, String verifiedTaskAdmissionId) {
            operation = single ? "单份质控" : "整次质控";
            admissionId = verifiedTaskAdmissionId;
        }

        void identify(Admission directory) {
            admissionId = directory.getAdmissionId();
            name = directory.getName();
            inpatientNo = directory.getInpatientNo();
        }

        void document(Document doc, String error) {
            documents.put(doc.metadata(), error);
        }

        BusinessException reject(String message) {
            failure = message;
            return new BusinessException(message);
        }

        Detail snapshot(Scope scope, QcStandard.Sheet sheet, QcTasks.Task task, QcWorkbench.Detail published) {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            Outcome result = null;
            Map<String, List<ClauseLog>> checks = new HashMap<>();
            Map<String, QcScoring.DocumentScore> scores = new HashMap<>();
            // Only project validated, published checks. Resumed and single runs may also contain older checks.
            if (published != null) {
                QcScoring.Result score = published.getResult();
                score.documentScores.forEach(doc -> scores.put(doc.documentId, doc));
                result = new Outcome(published.getAnalysisId(), published.getRow().getReviewed(), published.getRow().getExpected(),
                    score.unresolved, score.pending, score.untested, score.deductions);
                Map<String, String> labels = new HashMap<>();
                sheet.items.forEach(item -> item.clauses.forEach(c -> labels.put(c.key, c.label)));
                for (Check check : published.getChecks()) {
                    checks.computeIfAbsent(check.getDocumentId(), k -> new ArrayList<>()).add(
                        new ClauseLog(check.getClause(), labels.get(check.getClause()), check.getVerdict(),
                            check.getDefect() == null ? null : check.getDefect().title));
                }
            }
            List<DocumentLog> entries = new ArrayList<>();
            int failed = 0;
            for (Map.Entry<Document, String> entry : documents.entrySet()) {
                Document doc = entry.getKey();
                if (entry.getValue() != null) failed++;
                entries.add(new DocumentLog(doc.getId(), doc.getType(), doc.getTime(), doc.getState(), entry.getValue(),
                    checks.getOrDefault(doc.getId(), Collections.emptyList()),
                    entry.getValue() == null ? scores.get(doc.getId()) : null));
            }
            int completed = entries.size() - failed;
            String status = result == null || completed == 0 ? "失败" : failed > 0 ? "部分成功" : "成功";
            String reason = result == null ? failure : failed > 0 ? failed + " 份文书未完成，请查看文书明细" : null;
            Summary row = new Summary(UUID.randomUUID().toString(), admissionId, name, inpatientNo, operation,
                task != null && task.getTotal() > 1, scope.getUser(), startedAt, elapsed, sheet.revision, status, completed, failed);
            return new Detail(row, task == null ? null : task.getTaskId(), reason, entries, result);
        }
    }

    PageResponse<Summary> list(Scope scope, Filter filter) {
        if (filter.current < 1 || filter.size < 1 || filter.size > LIMIT) throw new BusinessException("请核对日志分页参数");
        return store.executions(scope, filter);
    }

    Detail get(Scope scope, String executionId) {
        return store.execution(scope, executionId);
    }
}
