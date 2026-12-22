package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.db.DatabaseDialect;
import com.regionalai.floatingball.server.common.util.AesUtils;
import org.mockito.Answers;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.mockito.Mockito.mock;

/** A test double for named JDBC calls, not a SQL engine. A new service can use the same backing rows. */
final class QcDatabaseFake implements TransactionOperations {
    private static final Pattern TABLE = Pattern.compile("c_ai_ipqc_(result|review_log|execution|task)");
    private static final Pattern PARAM = Pattern.compile(":([a-z_]+)");
    private final NamedParameterJdbcOperations jdbc = mock(NamedParameterJdbcOperations.class, this::invoke);
    private Map<String, List<Map<String, Object>>> tables = new HashMap<>();
    final List<String> commands = new ArrayList<>();
    final AesUtils aes = new AesUtils("test-only-qc-key");
    DatabaseDialect.Kind dialect = DatabaseDialect.Kind.OPENGAUSS;
    String failNext;
    boolean offline;

    QcStore store(QcAccess access, ObjectMapper json) {
        return new QcStore(jdbc, this, new DatabaseDialect(dialect), aes, json, access);
    }

    List<Map<String, Object>> rows(String name) {
        return tables.computeIfAbsent(name, k -> new ArrayList<>());
    }

    @Override
    public synchronized <T> T execute(TransactionCallback<T> action) {
        Map<String, List<Map<String, Object>>> before = new HashMap<>();
        tables.forEach((name, rows) -> before.put(name, rows.stream().map(HashMap::new).collect(Collectors.toList())));
        try {
            return action.doInTransaction(new SimpleTransactionStatus());
        } catch (RuntimeException | Error failure) {
            tables = before;
            throw failure;
        }
    }

    private synchronized Object invoke(InvocationOnMock call) throws Throwable {
        if (!Arrays.asList("query", "update").contains(call.getMethod().getName())) return Answers.RETURNS_DEFAULTS.answer(call);
        String sql = call.getArgument(0);
        commands.add(sql);
        if (offline) throw new DataAccessResourceFailureException("offline");
        if (sql.endsWith("WHERE 1=0")) return Collections.emptyList();
        Matcher table = TABLE.matcher(sql);
        if (!table.find()) throw new AssertionError(sql);
        String name = table.group(1);
        Map<String, Object> input = call.getArgument(1);
        Map<String, Object> args = new HashMap<>();
        Matcher params = PARAM.matcher(sql);
        while (params.find()) {
            String key = params.group(1);
            if (!input.containsKey(key)) throw new AssertionError("Missing bind " + key);
            Object value = input.get(key);
            if (value instanceof SqlParameterValue) value = ((SqlParameterValue) value).getValue();
            args.put(key, value);
        }
        if (sql.startsWith("INSERT")) {
            if (name.equals(failNext)) {
                failNext = null;
                throw new DataAccessResourceFailureException("synthetic failure");
            }
            String columns = sql.substring(sql.indexOf('(') + 1, sql.indexOf(')'));
            if (!sql.endsWith("VALUES (:" + columns.replace(",", ",:") + ")")) throw new AssertionError(sql);
            checkUnique(name, args);
            rows(name).add(0, args);
            return 1;
        }
        List<Map<String, Object>> selected = rows(name).stream().filter(row -> matches(row, sql, args))
            .collect(Collectors.toList());
        if (sql.startsWith("UPDATE c_ai_ipqc_task")) {
            for (Map<String, Object> row : selected) {
                if (sql.contains("SET status='interrupted'")) {
                    row.put("active_token", row.get("task_id"));
                    row.put("status", "interrupted");
                } else if (sql.contains("SET status='running'")) {
                    row.put("status", "running");
                } else {
                    for (String key : Arrays.asList("status", "finished_count", "partial_count", "failed_data", "active_token")) row.put(key, args.get(key));
                }
            }
            return selected.size();
        }
        if (!sql.startsWith("SELECT")) throw new AssertionError(sql);
        if (sql.contains("PARTITION BY admission_id")) {
            Set<Object> seen = new HashSet<>();
            selected.removeIf(row -> !((List<?>) args.get("ids")).contains(row.get("admission_id"))
                || !seen.add(row.get("admission_id")));
        }
        if (sql.startsWith("SELECT COUNT")) selected = Collections.singletonList(Collections.singletonMap("total_count", selected.size()));
        if (args.containsKey("start_row")) {
            selected = selected.stream().skip((long) args.get("start_row"))
                .limit((long) args.get("end_row") - (long) args.get("start_row")).collect(Collectors.toList());
        }
        if (sql.endsWith("LIMIT 1") || sql.endsWith("FIRST 1 ROWS ONLY")) selected = selected.subList(0, Math.min(1, selected.size()));
        if (sql.endsWith("LIMIT 100") || sql.endsWith("FIRST 100 ROWS ONLY")) selected = selected.subList(0, Math.min(100, selected.size()));
        return map(selected, call.getArgument(2));
    }

    private void checkUnique(String name, Map<String, Object> args) {
        if (name.equals("execution")) return;
        List<String> keys = new ArrayList<>(Arrays.asList("tenant_id", "org_id", "source_mode"));
        keys.addAll(name.equals("task") ? Arrays.asList("actor_id", "active_token") : Arrays.asList("admission_id", "version_no"));
        if (rows(name).stream().anyMatch(row -> keys.stream().allMatch(k -> Objects.equals(row.get(k), args.get(k))))) {
            throw new DuplicateKeyException("synthetic duplicate");
        }
    }

    private boolean matches(Map<String, Object> row, String sql, Map<String, Object> args) {
        String where = sql.substring(sql.indexOf(" WHERE "));
        for (String key : args.keySet()) {
            if (where.contains(key + "=:" + key) && !Objects.equals(args.get(key), row.get(key))) return false;
        }
        if (where.contains("version_no<=:version_no") && (long) row.get("version_no") > (long) args.get("version_no")) return false;
        if (where.contains("AND active_token='ACTIVE'") && !"ACTIVE".equals(row.get("active_token"))) return false;
        if (where.contains("AND status='queued'") && !"queued".equals(row.get("status"))) return false;
        if (where.contains("AND status='running'") && !"running".equals(row.get("status"))) return false;
        return !where.contains("finished_count=:expected") || row.get("finished_count").equals(args.get("expected"));
    }

    private Object map(List<Map<String, Object>> rows, Object mapper) throws SQLException {
        List<Object> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            ResultSet rs = mock(ResultSet.class, call -> {
                if (call.getArguments().length == 0) return Answers.RETURNS_DEFAULTS.answer(call);
                String key = call.getArgument(0);
                if (!row.containsKey(key)) throw new AssertionError("Unknown column " + key);
                Object value = row.get(key);
                switch (call.getMethod().getName()) {
                    case "getInt": return ((Number) value).intValue();
                    case "getLong": return ((Number) value).longValue();
                    case "getString": return (String) value;
                    default: throw new AssertionError(call.getMethod().getName());
                }
            });
            if (mapper instanceof RowCallbackHandler) ((RowCallbackHandler) mapper).processRow(rs);
            else result.add(((RowMapper<?>) mapper).mapRow(rs, result.size()));
        }
        return mapper instanceof RowCallbackHandler ? null : result;
    }
}
