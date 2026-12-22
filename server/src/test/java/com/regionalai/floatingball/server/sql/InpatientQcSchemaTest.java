package com.regionalai.floatingball.server.sql;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Static DDL contract only. No vendor driver or database is opened here. */
class InpatientQcSchemaTest {
    private static final String SCOPE = "tenant_id,org_id,source_mode,";
    private static final String VERSION = "analysis_id," + SCOPE + "admission_id,version_no,revision,";
    private static final String OWNER = SCOPE + "actor_id,";
    private static final Map<String, String> TABLES = new LinkedHashMap<>();
    static {
        TABLES.put("result", VERSION + "edition,deductions,directory_digest,reviewed_count,issue_count,result_data,created_at");
        TABLES.put("review_log", VERSION + "actor_id,patient_digest,previous_id,action_code,issue_id,operation_name,reason_data,operated_at,created_at");
        TABLES.put("task", "task_id," + OWNER + "revision,status,active_token,total_count,finished_count,partial_count,selected_data,failed_data,created_at,updated_at");
        TABLES.put("execution", "execution_id," + OWNER + "admission_id,analysis_id,task_id,revision,status,summary_data,detail_data,created_at");
    }

    @Test
    void verifyEveryColumnAndCommentIncludingDialectSpecificLongText() throws IOException {
        for (String dialect : Arrays.asList("oracle", "gaussdb", "gbase-postgresql")) {
            String sql = read(dialect, "init.sql");
            String docs = read(dialect, "README.md");
            boolean oracle = "oracle".equals(dialect);
            for (Map.Entry<String, String> entry : TABLES.entrySet()) {
                String name = "c_ai_ipqc_" + entry.getKey();
                assertTrue(docs.contains(name));
                assertTrue(sql.contains("COMMENT ON TABLE " + name + " IS '"));
                Matcher table = Pattern.compile("CREATE TABLE " + name + " \\(\\n(.*?)\\n\\);", Pattern.DOTALL).matcher(sql);
                assertTrue(table.find(), dialect + " " + name);
                String[] lines = table.group(1).split(",\\n");
                assertFalse(table.find(), "Duplicate " + name);
                String[] columns = entry.getValue().split(",");
                assertEquals(columns.length, lines.length);
                for (int i = 0; i < lines.length; i++) {
                    String column = columns[i];
                    String line = lines[i].trim();
                    assertTrue(line.startsWith(column + " "), line);
                    assertTrue(sql.contains("COMMENT ON COLUMN " + name + "." + column + " IS '"), column);
                    if (i == 0) assertTrue(line.endsWith(" PRIMARY KEY"), line);
                    if (column.endsWith("_data")) assertTrue(line.contains(oracle ? " CLOB" : " TEXT"), line);
                    if (column.equals("tenant_id") || column.equals("org_id") || column.equals("actor_id")) {
                        assertTrue(line.endsWith(oracle ? "VARCHAR2(128 CHAR) NOT NULL" : "VARCHAR(128) NOT NULL"), line);
                    }
                    if (column.equals("created_at") || column.equals("updated_at")) {
                        assertTrue(line.endsWith("TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL"), line);
                    }
                }
            }
        }
    }

    @Test
    void admissionVersionAndActiveOwnerAreUniqueAndHistoryHasIndexes() throws IOException {
        for (String dialect : Arrays.asList("oracle", "gaussdb", "gbase-postgresql")) {
            String sql = read(dialect, "init.sql").replace(", ", ",");
            assertTrue(sql.contains("CREATE UNIQUE INDEX uk_ipqc_result_version ON c_ai_ipqc_result (" + SCOPE + "admission_id,version_no)"));
            assertTrue(sql.contains("CREATE UNIQUE INDEX uk_ipqc_review_version ON c_ai_ipqc_review_log (" + SCOPE + "admission_id,version_no)"));
            assertTrue(sql.contains("CREATE UNIQUE INDEX uk_ipqc_task_active ON c_ai_ipqc_task (" + OWNER + "active_token)"));
            assertTrue(sql.contains("CREATE INDEX idx_ipqc_task_latest ON c_ai_ipqc_task (" + OWNER + "created_at)"));
            assertTrue(sql.contains("CREATE INDEX idx_ipqc_exec_owner ON c_ai_ipqc_execution (" + OWNER + "created_at)"));
            assertTrue(sql.contains("CREATE INDEX idx_ipqc_exec_admission ON c_ai_ipqc_execution (" + OWNER + "admission_id,created_at)"));
        }
    }

    private String read(String dialect, String file) throws IOException {
        Path path = Paths.get("src/main/resources/sql", dialect, file);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
