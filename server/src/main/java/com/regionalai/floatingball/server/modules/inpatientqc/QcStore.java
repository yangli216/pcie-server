package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.db.DatabaseDialect;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ConflictException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.common.util.AesUtils;
import com.regionalai.floatingball.server.modules.inpatientqc.QcAccess.Scope;
import com.regionalai.floatingball.server.modules.inpatientqc.QcExecutionLogs.Detail;
import com.regionalai.floatingball.server.modules.inpatientqc.QcExecutionLogs.Filter;
import com.regionalai.floatingball.server.modules.inpatientqc.QcExecutionLogs.Summary;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Admission;
import com.regionalai.floatingball.server.modules.inpatientqc.QcTasks.Task;
import com.regionalai.floatingball.server.modules.inpatientqc.QcWorkbench.Coverage;
import com.regionalai.floatingball.server.modules.inpatientqc.QcWorkbench.Log;
import com.regionalai.floatingball.server.modules.inpatientqc.QcWorkbench.Snapshot;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisContentNormalizer;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.StringUtils;

import javax.annotation.PostConstruct;
import java.sql.Types;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Admission results are shared within the institution. Tasks and execution logs are private to their owner. */
@Service
@lombok.extern.slf4j.Slf4j
class QcStore {
    // Part of the persisted directory digest. Keep existing results usable when resuming a mixed stay.
    private static final String LEGACY_DRAFT_DIGEST_TOKEN = "草稿-仅供查阅";
    private static final String SCOPE = " WHERE tenant_id=:tenant_id AND org_id=:org_id AND source_mode=:source_mode";
    private static final String OWNER = SCOPE + " AND actor_id=:actor_id";
    private static final String ADMISSION = SCOPE + " AND admission_id=:admission_id";
    private static final String ACTIVE_TASK = OWNER + " AND task_id=:task_id AND active_token='ACTIVE'";
    private static final String INTERRUPT = "UPDATE c_ai_ipqc_task SET status='interrupted',active_token=task_id,"
        + "updated_at=CURRENT_TIMESTAMP";
    private static final String ORDER_LOGS = " ORDER BY created_at DESC,execution_id DESC";

    private final NamedParameterJdbcOperations db;
    private final TransactionOperations tx;
    private final DatabaseDialect dialect;
    private final AesUtils aes;
    private final ObjectMapper json;
    private final QcAccess access;
    private final String mode;
    private volatile boolean ready;

    QcStore(NamedParameterJdbcOperations db, TransactionOperations tx, DatabaseDialect dialect, AesUtils aes,
            ObjectMapper json, QcAccess access) {
        this.db = db;
        this.tx = tx;
        this.dialect = dialect;
        this.aes = aes;
        this.json = json;
        this.access = access;
        this.mode = access.live() ? "LIVE" : "SIM";
    }

    @PostConstruct
    void recover() {
        if (!access.enabled()) return;
        try {
            initialize();
        } catch (DataAccessException ex) {
            // A site may roll out the schema separately. Retry on access without blocking other modules.
            log.warn("住院质控存储尚未就绪，后续访问将重试 ({})", ex.getClass().getSimpleName());
        }
    }

    private synchronized void initialize() {
        if (ready) return;
        for (String projection : Arrays.asList("analysis_id,version_no,directory_digest,reviewed_count,issue_count,result_data FROM c_ai_ipqc_result",
            "analysis_id,patient_digest,reason_data FROM c_ai_ipqc_review_log",
            "task_id,active_token,partial_count,selected_data,failed_data FROM c_ai_ipqc_task",
            "execution_id,summary_data,detail_data FROM c_ai_ipqc_execution")) {
            db.query("SELECT " + projection + " WHERE 1=0", Collections.emptyMap(), (rs, i) -> i);
        }
        // Single worker instance. Never resume remote calls with a previous login.
        db.update(INTERRUPT + " WHERE source_mode=:source_mode AND active_token='ACTIVE' "
            + "AND status IN ('queued','running')", Collections.singletonMap("source_mode", mode));
        ready = true;
    }

    private Map<String, Object> params(Scope scope) {
        Map<String, Object> args = new HashMap<>();
        args.put("tenant_id", scope.getTenant());
        args.put("org_id", scope.getOrg());
        args.put("source_mode", mode);
        args.put("actor_id", scope.getUser());
        return args;
    }

    // Include server-only PHIS metadata omitted by the public JSON view. Never serialize the document body.
    String directoryDigest(Admission record) {
        return PhisContentNormalizer.sha256(serialize(Arrays.asList(record.getAdmissionId(), record.getInpatientNo(),
            record.getName(), record.getDepartment(), record.getDoctor(), record.getAdmitted(), record.getDischarged(),
            record.getStage(), record.isSeparate(), record.getPatientId(), new TreeMap<>(record.getClinicalContext()),
            record.getDocuments().stream().map(d -> Arrays.asList(d.getId(), d.getType(), d.getTime(), d.getTitleTime(),
                d.draft() ? LEGACY_DRAFT_DIGEST_TOKEN : d.getState(), d.getSourceId(), d.getVersion())).collect(Collectors.toList()))));
    }

    Map<String, Coverage> coverage(Scope scope, List<Admission> records) {
        if (records.isEmpty()) return Collections.emptyMap();
        Map<String, Object> args = params(scope);
        args.put("ids", records.stream().map(Admission::getAdmissionId).collect(Collectors.toList()));
        return jdbc(() -> {
            Map<String, Coverage> result = new HashMap<>();
            db.query("SELECT admission_id,directory_digest,revision,reviewed_count,issue_count FROM "
                + "(SELECT admission_id,directory_digest,revision,reviewed_count,issue_count,"
                + "ROW_NUMBER() OVER (PARTITION BY admission_id ORDER BY version_no DESC) AS rn FROM c_ai_ipqc_result"
                + SCOPE + " AND admission_id IN (:ids)) ranked WHERE rn=1", args, (RowCallbackHandler) rs -> {
                    result.put(rs.getString("admission_id"), new Coverage(rs.getString("directory_digest"),
                        rs.getInt("revision"), rs.getInt("reviewed_count"), rs.getInt("issue_count")));
                });
            return result;
        });
    }

    Snapshot latest(Scope scope, String admissionId) {
        Map<String, Object> args = params(scope);
        args.put("admission_id", admissionId);
        return jdbc(() -> db.query("SELECT analysis_id,version_no,result_data FROM c_ai_ipqc_result" + ADMISSION
            + " ORDER BY version_no DESC " + dialect.firstRows(1), args, (rs, i) -> {
                Snapshot snapshot = decode(rs.getString("result_data"), Snapshot.class);
                if (!rs.getString("analysis_id").equals(snapshot.getId()) || rs.getLong("version_no") != snapshot.getVersion()) {
                    throw unavailable();
                }
                return snapshot;
            }).stream().findFirst().orElse(null));
    }

    List<Log> history(Scope scope, Admission record, long version) {
        Map<String, Object> args = params(scope);
        args.put("admission_id", record.getAdmissionId());
        args.put("patient_digest", PhisContentNormalizer.sha256(serialize(record.getPatientId())));
        args.put("version_no", version);
        return jdbc(() -> db.query("SELECT operation_name,actor_id,operated_at,reason_data,revision FROM c_ai_ipqc_review_log"
            + ADMISSION + " AND patient_digest=:patient_digest AND version_no<=:version_no ORDER BY version_no DESC "
            + dialect.firstRows(100), args, (rs, i) -> {
                String reason = rs.getString("reason_data");
                return new Log(rs.getString("operation_name"), rs.getString("actor_id"), rs.getString("operated_at"),
                    reason == null ? "" : decode(reason, String.class), rs.getInt("revision"));
            }));
    }

    void publish(Scope scope, Admission record, Snapshot next, String previousId, Log entry,
                 String action, String issueId, Detail execution, Task task) {
        Map<String, Object> args = params(scope);
        args.put("admission_id", record.getAdmissionId());
        args.put("analysis_id", next.getId());
        args.put("version_no", next.getVersion());
        args.put("edition", next.getSheet().edition);
        args.put("revision", next.getSheet().revision);
        args.put("deductions", next.getResult().deductions);
        Coverage summary = next.coverage();
        args.put("directory_digest", summary.getDirectoryDigest());
        args.put("reviewed_count", summary.getReviewed());
        args.put("issue_count", summary.getIssues());
        args.put("result_data", encode(next));
        args.put("patient_digest", PhisContentNormalizer.sha256(serialize(record.getPatientId())));
        args.put("previous_id", nullable(previousId));
        args.put("action_code", action);
        args.put("issue_id", nullable(issueId));
        args.put("operation_name", entry.getOperation());
        args.put("reason_data", StringUtils.hasText(entry.getReason()) ? encode(entry.getReason()) : new SqlParameterValue(textType(), null));
        args.put("operated_at", entry.getTime());
        jdbc(() -> tx.execute(status -> {
            // Unique (scope, admission, version) arbitrates stale reviews and competing analyses.
            try {
                db.update("INSERT INTO c_ai_ipqc_result (analysis_id,tenant_id,org_id,source_mode,admission_id,"
                    + "version_no,revision,edition,deductions,directory_digest,reviewed_count,issue_count,result_data)"
                    + " VALUES (:analysis_id,:tenant_id,:org_id,:source_mode,:admission_id,:version_no,:revision,"
                    + ":edition,:deductions,:directory_digest,:reviewed_count,:issue_count,:result_data)", args);
            } catch (DuplicateKeyException stale) {
                throw new ConflictException("IPQC_STALE", "文书或质控结果已变化，请刷新后重试");
            }
            db.update("INSERT INTO c_ai_ipqc_review_log (analysis_id,tenant_id,org_id,source_mode,admission_id,"
                + "version_no,revision,actor_id,patient_digest,previous_id,action_code,issue_id,operation_name,reason_data,"
                + "operated_at) VALUES (:analysis_id,:tenant_id,:org_id,:source_mode,:admission_id,:version_no,:revision,"
                + ":actor_id,:patient_digest,:previous_id,:action_code,:issue_id,:operation_name,:reason_data,:operated_at)", args);
            if (execution != null) appendExecution(scope, execution, task);
            return null;
        }));
    }

    void failed(Scope scope, Detail execution, Task task) {
        jdbc(() -> tx.execute(status -> {
            appendExecution(scope, execution, task);
            return null;
        }));
    }

    private void appendExecution(Scope scope, Detail detail, Task task) {
        Summary row = detail.getSummary();
        Map<String, Object> args = params(scope);
        args.put("execution_id", row.getExecutionId());
        args.put("admission_id", nullable(row.getAdmissionId()));
        args.put("analysis_id", nullable(detail.getResult() == null ? null : detail.getResult().getAnalysisId()));
        args.put("task_id", nullable(detail.getTaskId()));
        args.put("revision", row.getRevision());
        args.put("status", row.getStatus());
        args.put("summary_data", encode(row));
        args.put("detail_data", encode(detail));
        db.update("INSERT INTO c_ai_ipqc_execution (execution_id,tenant_id,org_id,source_mode,actor_id,admission_id,"
            + "analysis_id,task_id,revision,status,summary_data,detail_data) VALUES (:execution_id,:tenant_id,:org_id,"
            + ":source_mode,:actor_id,:admission_id,:analysis_id,:task_id,:revision,:status,:summary_data,:detail_data)", args);
        if (task != null) advance(scope, task, detail);
    }

    void createTask(Scope scope, Task task, int revision) {
        Map<String, Object> args = params(scope);
        args.put("task_id", task.getTaskId());
        args.put("revision", revision);
        args.put("status", task.getStatus());
        args.put("active_token", "ACTIVE");
        args.put("total_count", task.getTotal());
        args.put("finished_count", 0);
        args.put("partial_count", 0);
        args.put("selected_data", encode(task.getAdmissionIds()));
        args.put("failed_data", encode(task.getFailed()));
        jdbc(() -> {
            try {
                return db.update("INSERT INTO c_ai_ipqc_task (task_id,tenant_id,org_id,source_mode,actor_id,revision,"
                    + "status,active_token,total_count,finished_count,partial_count,selected_data,failed_data) VALUES (:task_id,"
                    + ":tenant_id,:org_id,:source_mode,:actor_id,:revision,:status,:active_token,:total_count,"
                    + ":finished_count,:partial_count,:selected_data,:failed_data)", args);
            } catch (DuplicateKeyException busy) {
                throw new BusinessException("已有质控任务正在执行");
            }
        });
    }

    void markRunning(Scope scope, String id) {
        Map<String, Object> args = params(scope);
        args.put("task_id", id);
        int changed = jdbc(() -> db.update("UPDATE c_ai_ipqc_task SET status='running',updated_at=CURRENT_TIMESTAMP"
            + ACTIVE_TASK + " AND status='queued'", args));
        if (changed != 1) throw unavailable();
    }

    void interrupt(Scope scope, String id) {
        Map<String, Object> args = params(scope);
        args.put("task_id", id);
        jdbc(() -> db.update(INTERRUPT + ACTIVE_TASK, args));
    }

    private void advance(Scope scope, Task task, Detail detail) {
        Map<String, String> failed = new LinkedHashMap<>(task.getFailed());
        Summary summary = detail.getSummary();
        if (!"成功".equals(summary.getStatus())) failed.put(summary.getAdmissionId(), detail.getReason());
        int finished = task.getFinished() + 1;
        int partial = task.getPartialCount() + ("部分成功".equals(summary.getStatus()) ? 1 : 0);
        boolean done = finished == task.getTotal();
        String state = "running";
        if (done) {
            boolean allFailed = failed.size() == finished && partial == 0;
            state = failed.isEmpty() ? "completed" : allFailed ? "failed" : "partial";
        }
        Map<String, Object> args = params(scope);
        args.put("task_id", task.getTaskId());
        args.put("expected", task.getFinished());
        args.put("finished_count", finished);
        args.put("partial_count", partial);
        args.put("failed_data", encode(failed));
        args.put("status", state);
        args.put("active_token", done ? task.getTaskId() : "ACTIVE");
        int changed = db.update("UPDATE c_ai_ipqc_task SET status=:status,active_token=:active_token,"
            + "finished_count=:finished_count,partial_count=:partial_count,failed_data=:failed_data,updated_at=CURRENT_TIMESTAMP"
            + ACTIVE_TASK + " AND status='running' AND finished_count=:expected", args);
        if (changed != 1) throw unavailable();
    }

    Task task(Scope scope, String id) {
        Map<String, Object> args = params(scope);
        boolean latest = "latest".equals(id);
        if (!latest) args.put("task_id", id);
        String suffix = latest ? " ORDER BY CASE WHEN active_token='ACTIVE' THEN 0 ELSE 1 END,created_at DESC,task_id DESC "
            + dialect.firstRows(1) : " AND task_id=:task_id";
        return jdbc(() -> db.query("SELECT task_id,total_count,finished_count,partial_count,failed_data,selected_data,status "
            + "FROM c_ai_ipqc_task" + OWNER + suffix, args, (rs, i) -> {
                int total = rs.getInt("total_count");
                int finished = rs.getInt("finished_count");
                String state = rs.getString("status");
                @SuppressWarnings("unchecked")
                Map<String, String> failed = decode(rs.getString("failed_data"), LinkedHashMap.class);
                String[] selected = decode(rs.getString("selected_data"), String[].class);
                if (selected.length != total || finished < 0 || finished > total) throw unavailable();
                if ("interrupted".equals(state)) {
                    for (int index = finished; index < total; index++) failed.put(selected[index], "任务中断，请重试");
                }
                return new Task(rs.getString("task_id"), Collections.unmodifiableList(Arrays.asList(selected)),
                    finished, rs.getInt("partial_count"), failed, state);
            }).stream().findFirst().orElse(null));
    }

    PageResponse<Summary> executions(Scope scope, Filter filter) {
        Map<String, Object> args = params(scope);
        String where = " FROM c_ai_ipqc_execution" + OWNER;
        if (StringUtils.hasText(filter.getAdmissionId())) {
            args.put("admission_id", filter.getAdmissionId());
            where += " AND admission_id=:admission_id";
        }
        if (StringUtils.hasText(filter.getStatus())) {
            args.put("status", filter.getStatus());
            where += " AND status=:status";
        }
        long offset = (filter.getCurrent() - 1L) * filter.getSize();
        String from = where;
        return jdbc(() -> {
            // Names and inpatient numbers are encrypted. Only inspect this operator's filtered summaries.
            if (StringUtils.hasText(filter.getKeyword())) {
                List<Summary> page = new ArrayList<>();
                long[] matches = {0};
                db.query("SELECT summary_data" + from + ORDER_LOGS, args, (RowCallbackHandler) rs -> {
                    Summary row = decode(rs.getString("summary_data"), Summary.class);
                    if (!filter.matches(row)) return;
                    if (matches[0] >= offset && page.size() < filter.getSize()) page.add(row);
                    matches[0]++;
                });
                return new PageResponse<>(filter.getCurrent(), filter.getSize(), matches[0], page);
            }
            long total = db.query("SELECT COUNT(*) AS total_count" + from, args, (rs, i) -> rs.getLong("total_count")).get(0);
            args.put("start_row", offset);
            args.put("end_row", offset + filter.getSize());
            List<Summary> page = offset >= total ? Collections.emptyList() :
                db.query("SELECT summary_data FROM (SELECT summary_data,ROW_NUMBER() OVER (" + ORDER_LOGS
                    + ") AS row_no" + from + ") page_rows WHERE row_no>:start_row AND row_no<=:end_row ORDER BY row_no",
                    args, (rs, i) -> decode(rs.getString("summary_data"), Summary.class));
            return new PageResponse<>(filter.getCurrent(), filter.getSize(), total, page);
        });
    }

    Detail execution(Scope scope, String id) {
        Map<String, Object> args = params(scope);
        args.put("execution_id", id);
        return jdbc(() -> db.query("SELECT detail_data FROM c_ai_ipqc_execution" + OWNER + " AND execution_id=:execution_id",
            args, (rs, i) -> decode(rs.getString("detail_data"), Detail.class)).stream().findFirst()
            .orElseThrow(() -> new BusinessException("未找到本人的执行日志")));
    }

    private Object nullable(String value) {
        return value == null ? new SqlParameterValue(Types.VARCHAR, null) : value;
    }

    private int textType() {
        return dialect.isPgCompatible() ? Types.VARCHAR : Types.CLOB;
    }

    private String serialize(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw unavailable();
        }
    }

    private SqlParameterValue encode(Object value) {
        try {
            return new SqlParameterValue(textType(), aes.encrypt(serialize(value)));
        } catch (IllegalStateException failure) {
            throw unavailable();
        }
    }

    private <T> T decode(String value, Class<T> type) {
        try {
            return Objects.requireNonNull(json.readValue(aes.decrypt(value), type));
        } catch (JsonProcessingException | RuntimeException ex) {
            throw unavailable();
        }
    }

    private <T> T jdbc(Supplier<T> operation) {
        try {
            if (!ready) initialize();
            return operation.get();
        } catch (DataAccessException | TransactionException ex) {
            throw unavailable();
        }
    }

    private ServiceUnavailableException unavailable() {
        return new ServiceUnavailableException("IPQC_STORAGE", "住院质控存储不可用，请核对数据库和密钥");
    }
}
