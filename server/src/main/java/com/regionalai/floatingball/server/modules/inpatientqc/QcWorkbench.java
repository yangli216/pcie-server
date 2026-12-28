package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ConflictException;
import com.regionalai.floatingball.server.common.exception.ForbiddenException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.modules.inpatientqc.QcAccess.Scope;
import com.regionalai.floatingball.server.modules.inpatientqc.QcExecutionLogs.Attempt;
import com.regionalai.floatingball.server.modules.inpatientqc.QcScoring.Check;
import com.regionalai.floatingball.server.modules.inpatientqc.QcScoring.Decision;
import com.regionalai.floatingball.server.modules.inpatientqc.QcScoring.Issue;
import com.regionalai.floatingball.server.modules.inpatientqc.QcScoring.Result;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Admission;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Document;
import com.regionalai.floatingball.server.modules.inpatientqc.QcStandard.Sheet;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisContentNormalizer;
import lombok.Data;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Service
class QcWorkbench {
    private final QcSource source;
    private final QcReader reader;
    private final SimulatedQcSource examples;
    private final QcStandard standard;
    private final QcAccess access;
    private final QcStore store;
    private final Set<List<String>> running = ConcurrentHashMap.newKeySet();

    QcWorkbench(QcSource source, QcReader reader, QcStandard standard, QcAccess access, QcStore store) {
        this.source = source;
        this.reader = reader;
        this.examples = source instanceof SimulatedQcSource ? (SimulatedQcSource) source : new SimulatedQcSource();
        this.standard = standard;
        this.access = access;
        this.store = store;
    }

    @Value
    static class Log {
        String operation;
        String actor;
        String time;
        String reason;
        int revision;
    }

    @Value
    @lombok.Builder
    @lombok.extern.jackson.Jacksonized
    static class Snapshot {
        String id;
        long version;
        Sheet sheet;
        String directoryDigest;
        Map<String, String> bodyDigests;
        List<Check> checks;
        Map<String, Decision> decisions;
        Result result;
        Set<String> failedDocumentIds;

        Coverage coverage() {
            int reviewed = (int) checks.stream().map(Check::getDocumentId).distinct().count();
            return new Coverage(directoryDigest, sheet.revision, reviewed, result.unresolved);
        }
    }

    @Value
    static class Coverage {
        String directoryDigest;
        int revision;
        int reviewed;
        int issues;
    }

    @Value
    static class Row {
        Admission record;
        String status;
        int reviewed;
        int expected;
        int draftCount;
        int issues;
        boolean outdated;
        boolean canResume;
        boolean canAnalyze;
    }

    @Value
    static class Detail {
        Row row;
        String analysisId;
        Integer revision;
        List<Check> checks;
        Result result;
        Set<String> failedDocumentIds;
        List<Log> history;
        Map<String, String> clauseLabels;
    }

    @Data
    public static class Filter {
        private String from, to, name, inpatientNo, department, doctor, stage, status;
        private int current = 1, size = 10;
    }

    public static class Review {
        public String baseAnalysisId, reason;
    }

    @Value
    static class Preview {
        String prompt;
        String admissionId;
        Map<String, String> documents;
        List<Check> checks;
        Result result;
    }

    PageResponse<Row> list(Scope scope, Filter filter) {
        LocalDate end, start;
        try {
            end = StringUtils.hasText(filter.to) ? LocalDate.parse(filter.to) : LocalDate.now();
            start = StringUtils.hasText(filter.from) ? LocalDate.parse(filter.from) : end.minusDays(6);
        } catch (DateTimeParseException ex) {
            throw new BusinessException("请使用有效的入院日期");
        }
        if (end.isBefore(start) || end.isAfter(start.plusYears(1).minusDays(1))
            || filter.current < 1 || filter.size < 1 || filter.size > 100) {
            throw new BusinessException("请核对分页及入院日期，日期跨度限一年");
        }
        int revision = standard.get(scope).revision;
        List<Row> rows = new ArrayList<>();
        boolean statusFilter = StringUtils.hasText(filter.status);
        boolean local = statusFilter || StringUtils.hasText(filter.department) || StringUtils.hasText(filter.doctor)
            || StringUtils.hasText(filter.stage);
        long offset = (filter.current - 1L) * filter.size;
        int size = local ? 100 : filter.size;
        int page = local ? 1 : filter.current;
        long total = -1;
        int matched = 0;
        Set<String> seen = new HashSet<>();
        do {
            PageResponse<Admission> batch = source.page(scope,
                new QcSource.Search(start, end, filter.name, filter.inpatientNo, page, size));
            if (total != -1 && total != batch.getTotal()) throw stale();
            total = batch.getTotal();
            Map<String, Coverage> coverage = store.coverage(scope, batch.getRecords());
            for (Admission record : batch.getRecords()) {
                if (!seen.add(record.getAdmissionId())) throw stale();
                if (!contains(record.getDepartment(), filter.department) || !contains(record.getDoctor(), filter.doctor)
                    || !exact(record.getStage(), filter.stage)) continue;
                Coverage summary = coverage.get(record.getAdmissionId());
                boolean visible = !local || (matched >= offset && rows.size() < filter.size);
                // Only reviewed states can be ruled out without checking the directory.
                if (statusFilter && summary == null &&
                    ("部分质控".equals(filter.status) || "已质控".equals(filter.status))) continue;
                if (visible || statusFilter) {
                    Row row = row(source.withDirectory(scope, record), summary, revision);
                    if (!exact(row.status, filter.status)) continue;
                    if (visible) rows.add(row);
                }
                matched++;
            }
            if (!local) return new PageResponse<>(filter.current, filter.size, total, rows);
            if (batch.getRecords().isEmpty() && seen.size() < total) throw stale();
            page++;
        } while (seen.size() < total);
        return new PageResponse<>(filter.current, filter.size, matched, rows);
    }

    private boolean contains(String value, String keyword) {
        return !StringUtils.hasText(keyword) || (value != null && value.contains(keyword.trim()));
    }

    private boolean exact(String value, String keyword) {
        return !StringUtils.hasText(keyword) || keyword.trim().equals(value);
    }

    private Snapshot current(Admission record, Snapshot snapshot) {
        return snapshot != null && snapshot.directoryDigest.equals(store.directoryDigest(record)) ? snapshot : null;
    }

    private Map<String, String> bodyDigests(Admission record) {
        Map<String, String> digests = new HashMap<>();
        for (Document doc : record.getDocuments()) {
            if (doc.readable()) digests.put(doc.getId(), PhisContentNormalizer.sha256(doc.getBody()));
        }
        return digests;
    }

    private Snapshot checkedEvidence(Admission loaded, Snapshot snapshot) {
        Snapshot candidate = current(loaded, snapshot);
        if (candidate == null) return null;
        // The directory has no content revision. Never reuse a check if its evidence changed or disappeared.
        Map<String, String> now = bodyDigests(loaded);
        return now.entrySet().containsAll(candidate.bodyDigests.entrySet()) ? candidate : null;
    }

    private String unreviewedStatus(Admission record) {
        if (record.isSeparate()) return "另评";
        if (record.getDocuments().isEmpty()) return "暂无文书";
        if (record.canAnalyze()) return "待质控";
        return record.getDocuments().stream().allMatch(d -> "佐证".equals(d.getState())) ? "仅有佐证" : "暂无可评文书";
    }

    private Row row(Admission record, Coverage summary, int currentRevision) {
        if (summary != null && !summary.directoryDigest.equals(store.directoryDigest(record))) summary = null;
        int expected = (int) record.getDocuments().stream().filter(d -> !"佐证".equals(d.getState())).count();
        int reviewed = summary == null ? 0 : summary.reviewed;
        String status = reviewed == 0 ? unreviewedStatus(record) : reviewed < expected ? "部分质控" : "已质控";
        boolean outdated = summary != null && summary.revision != currentRevision;
        long eligible = record.getDocuments().stream().filter(Document::eligible).count();
        int drafts = (int) record.getDocuments().stream().filter(Document::draft).count();
        return new Row(record.metadata(), status, reviewed, expected, drafts, summary == null ? 0 : summary.issues,
            outdated, !outdated && reviewed > 0 && reviewed < eligible, record.canAnalyze());
    }

    Detail detail(Scope scope, String id) {
        Admission record = source.directory(scope, id);
        Snapshot snapshot = current(record, store.latest(scope, id));
        if (access.live() && snapshot != null) {
            snapshot = checkedEvidence(source.load(scope, record), snapshot);
        }
        if (snapshot != null && snapshot.result.documentScores == null) {
            // Old encrypted snapshots contain all the validated inputs. Never use today's standard for them.
            snapshot.result.documentScores = QcScoring.documentScores(snapshot.sheet, "已出院".equals(record.getStage()),
                snapshot.checks, snapshot.decisions);
        }
        return detail(record, snapshot, standard.get(scope).revision, snapshot == null ? Collections.emptyList()
            : store.history(scope, record, snapshot.version));
    }

    private Detail detail(Admission record, Snapshot snapshot, int revision, List<Log> history) {
        snapshot = current(record, snapshot);
        Row row = row(record, snapshot == null ? null : snapshot.coverage(), revision);
        return snapshot == null
            ? new Detail(row, null, null, Collections.emptyList(), null, Collections.emptySet(), Collections.emptyList(), Collections.emptyMap())
            : new Detail(row, snapshot.id, snapshot.sheet.revision, snapshot.checks, snapshot.result,
                snapshot.failedDocumentIds, history, snapshot.sheet.clauseLabels());
    }

    String body(Scope scope, String id, String doc) {
        return source.body(scope, id, doc);
    }

    Preview preview(Scope scope, QcStandard.Edit edit) {
        Sheet sheet = standard.draft(scope, edit);
        QcStandard.Item item = sheet.item(edit.itemId);
        Admission record = examples.get(scope, "13".equals(item.id) ? "SIM-103" : "SIM-101");
        List<Check> checks = new ArrayList<>();
        Map<String, String> evidence = new LinkedHashMap<>();
        for (Document doc : record.getDocuments()) {
            evidence.put(doc.getType() + " " + doc.getTime(), doc.getBody());
            if (doc.getType().equals(item.scope)) checks.addAll(read(scope, sheet, Collections.singletonList(item), record, doc));
        }
        return new Preview(sheet.prompt(item), record.getAdmissionId(), evidence, checks,
            QcScoring.calculate(sheet, record, checks, Collections.emptyMap()));
    }

    private List<Check> read(Scope scope, Sheet sheet, List<QcStandard.Item> items, Admission record, Document doc) {
        QcReader.Request request = new QcReader.Request(scope, sheet, items, record, doc);
        List<Check> checks;
        try {
            checks = reader.read(request);
        } catch (BusinessException | ForbiddenException | ConflictException | ServiceUnavailableException invalid) {
            throw invalid;
        } catch (RuntimeException unavailable) {
            throw new ServiceUnavailableException("IPQC_READER", "文书判读失败，请重试");
        }
        Set<String> expected = items.stream().flatMap(item -> item.clauses.stream()).filter(c -> c.included).map(c -> c.key).collect(Collectors.toSet());
        if (checks.stream().anyMatch(c -> !doc.getId().equals(c.getDocumentId()) || !expected.contains(c.getClause()))
            || !expected.equals(checks.stream().map(Check::getClause).collect(Collectors.toSet()))) {
            throw new BusinessException("试评返回的文书或条款不完整");
        }
        return checks;
    }

    Detail analyze(Scope scope, String id, String documentId, Sheet sheet) {
        return analyze(scope, id, documentId, sheet, null);
    }

    Detail analyze(Scope scope, String id, String documentId, Sheet sheet, QcTasks.Task task) {
        // Task admission IDs were checked at submission. Do not log unverified request values.
        Attempt attempt = new Attempt(documentId != null, task == null ? null : id);
        Detail published = null;
        try {
            attempt.failure = "会话已失效，请重新登录";
            access.validate(scope);
            List<String> key = scope.record(id);
            if (!running.add(key)) throw attempt.reject("该次住院已有质控任务正在执行");
            try {
                published = evaluate(scope, id, documentId, sheet, attempt, task);
                return published;
            } finally {
                running.remove(key);
            }
        } catch (ConflictException conflict) {
            if ("IPQC_STALE".equals(conflict.getCode())) attempt.failure = "文书或质控结果已变化，请刷新后重试";
            if ("IPQC_REVISION".equals(conflict.getCode())) attempt.failure = "评分标准已更新，请刷新后重试";
            throw conflict;
        } finally {
            if (published == null) store.failed(scope, attempt.snapshot(scope, sheet, task, null), task);
        }
    }

    private Detail evaluate(Scope scope, String id, String documentId, Sheet sheet, Attempt attempt, QcTasks.Task task) {
        attempt.failure = "无法核对住院目录";
        Admission directory = source.directory(scope, id);
        attempt.identify(directory);
        if (directory.isSeparate()) throw attempt.reject("特殊住院需另评");
        if (documentId != null) {
            attempt.failure = "该次住院中未找到文书";
            Document selected = directory.document(documentId);
            if (!selected.eligible()) throw attempt.reject("该文书不支持单份质控");
        }
        if (!directory.canAnalyze()) throw attempt.reject(unreviewedStatus(directory) + "，暂无可质控的文书");
        attempt.failure = "无法读取或核对本次住院文书";
        Admission record = source.load(scope, directory);
        if (!directory.equals(record.metadata())) throw stale();
        Snapshot base = store.latest(scope, id);
        Snapshot previous = checkedEvidence(record, base);
        List<Check> checks = new ArrayList<>();
        Map<String, Decision> decisions = new HashMap<>();
        Set<String> alreadyReviewed = new HashSet<>();
        Set<String> failed = new LinkedHashSet<>();
        ServiceUnavailableException readerFailure = null;
        if (documentId == null && previous != null && row(record, previous.coverage(), sheet.revision).canResume) {
            attempt.operation = "补评待评文书";
            previous.checks.forEach(check -> alreadyReviewed.add(check.getDocumentId()));
            checks.addAll(previous.checks);
            decisions.putAll(previous.decisions);
        }
        if (documentId != null) {
            Document target = record.document(documentId);
            if (!target.readable()) {
                attempt.document(target, "正文暂不可读");
                throw attempt.reject("文书暂不可读，请重试");
            }
            if (previous != null) {
                if (previous.sheet.revision != sheet.revision) throw QcRevisionStore.conflict();
                failed.addAll(previous.failedDocumentIds);
                failed.remove(documentId);
                previous.checks.stream().filter(c -> !documentId.equals(c.getDocumentId())).forEach(checks::add);
                decisions.putAll(previous.decisions);
                for (Issue issue : previous.result.issues) {
                    if (issue.evidence.stream().anyMatch(c -> documentId.equals(c.getDocumentId()))) decisions.remove(issue.id);
                }
            }
        }
        attempt.failure = "文书判读或条款校验失败";
        for (Document doc : record.getDocuments()) {
            if (!doc.eligible() || alreadyReviewed.contains(doc.getId())
                || (documentId != null && !documentId.equals(doc.getId()))) continue;
            if (!doc.readable()) {
                attempt.document(doc, "正文暂不可读");
                failed.add(doc.getId());
                continue;
            }
            try {
                List<QcStandard.Item> items = sheet.items.stream()
                    .filter(item -> item.included && item.scope.equals(doc.getType())).collect(Collectors.toList());
                List<Check> perDocument = items.isEmpty() ? Collections.emptyList() : read(scope, sheet, items, record, doc);
                checks.addAll(perDocument);
                attempt.document(doc, perDocument.isEmpty() ? "无适用的试评条款" : null);
            } catch (ServiceUnavailableException error) {
                attempt.document(doc, "文书判读失败");
                if (documentId != null) throw error;
                readerFailure = error;
                failed.add(doc.getId());
            } catch (RuntimeException invalid) {
                attempt.document(doc, attempt.failure);
                throw invalid;
            }
        }
        if (checks.isEmpty() && readerFailure != null) throw readerFailure;
        if (checks.isEmpty()) throw attempt.reject(failed.isEmpty() ? "没有可试评的文书" : "文书读取或判读失败，请重试");
        attempt.failure = "评分标准校验失败";
        if (standard.get(scope).revision != sheet.revision) throw QcRevisionStore.conflict();
        attempt.failure = "质控结果校验或发布失败";
        return publish(scope, record, sheet, base, checks, decisions, failed,
            documentId != null ? "单份质控 " + documentId : attempt.operation,
            "", sheet.revision, "analyze", null, attempt, task);
    }

    Detail review(Scope scope, String id, String issueId, String action, Review input) {
        Admission record = source.get(scope, id);
        Snapshot previous = checkedEvidence(record, store.latest(scope, id));
        if (previous == null || !previous.id.equals(input.baseAnalysisId)) throw stale();
        Issue issue = previous.result.issues.stream().filter(x -> x.id.equals(issueId)).findFirst()
            .orElseThrow(() -> new BusinessException("本次质控不存在该问题"));
        boolean restore = "restore".equals(action);
        boolean confirm = "confirm".equals(action);
        if (restore != (issue.ignored || issue.confirmed) || (confirm && (!issue.veto || !"已出院".equals(record.getStage())))
            || (!restore && !confirm && !"ignore".equals(action))) throw new BusinessException("不支持该复核操作");
        String reason = restore || input.reason == null ? "" : input.reason.trim();
        if (!restore && (!StringUtils.hasText(reason) || reason.length() > 200)) {
            throw new BusinessException("请填写 1 至 200 字复核原因");
        }
        Map<String, Decision> decisions = new HashMap<>(previous.decisions);
        if (restore) decisions.remove(issueId);
        else decisions.put(issueId, new Decision(action, reason, scope.getUser(), now()));
        return publish(scope, record, previous.sheet, previous, previous.checks, decisions, previous.failedDocumentIds,
            (restore ? "恢复" : confirm ? "确认否决" : "忽略") + " · " + issue.title, reason, standard.get(scope).revision, action, issueId, null, null);
    }

    private Detail publish(Scope scope, Admission record, Sheet sheet, Snapshot previous, List<Check> checks,
                           Map<String, Decision> decisions, Set<String> failed, String operation, String reason, int revision,
                           String action, String issueId, Attempt attempt, QcTasks.Task task) {
        Admission directory = record.metadata();
        Admission latest = source.directory(scope, record.getAdmissionId());
        if (!directory.equals(latest)) throw stale();
        // PHIS does not guarantee a content revision. Verify the documents used by the model again.
        if (access.live()) {
            if (!bodyDigests(record).equals(bodyDigests(source.load(scope, latest)))) throw stale();
            if (standard.get(scope).revision != revision) throw QcRevisionStore.conflict();
        }
        // Keep the same project order for full runs, resumed runs and single-document replacements.
        checks = new ArrayList<>(checks);
        checks.sort(Comparator.comparing(Check::itemId).thenComparing(Check::getDocumentId));
        Result result = QcScoring.calculate(sheet, record, checks, decisions);
        Log entry = new Log(operation, scope.getUser(), now(), reason, sheet.revision);
        long version = previous == null ? 1 : previous.version + 1;
        Snapshot next = new Snapshot(UUID.randomUUID().toString(), version, sheet, store.directoryDigest(record),
            bodyDigests(record), checks, decisions, result, failed);
        List<Log> history = new ArrayList<>();
        history.add(entry);
        if (previous != null) {
            List<Log> earlier = store.history(scope, record, previous.version);
            history.addAll(earlier.subList(0, Math.min(99, earlier.size())));
        }
        Detail detail = detail(record, next, revision, history);
        access.validate(scope);
        QcExecutionLogs.Detail execution = attempt == null ? null : attempt.snapshot(scope, sheet, task, detail);
        store.publish(scope, record, next, previous == null ? null : previous.id, entry, action, issueId, execution, task);
        return detail;
    }

    private String now() {
        return LocalDateTime.now().withNano(0).toString().replace('T', ' ');
    }

    private ConflictException stale() {
        return new ConflictException("IPQC_STALE", "文书或质控结果已变化，请刷新后复核");
    }
}
