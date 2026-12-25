package com.regionalai.floatingball.server.sql;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.assertj.core.api.Assertions.assertThat;

class EmrQcSchemaTest {

    @Test
    void threeDialectsDefineBothQcRolesWithoutGrantingThem() throws Exception {
        for (String dialect : new String[]{"oracle", "gaussdb", "gbase-postgresql"}) {
            String sql = read(Paths.get("src/main/resources/sql", dialect, "init.sql"));
            assertThat(sql).as(dialect).contains("CREATE TABLE c_ai_bbp_admin_grant (",
                "CREATE UNIQUE INDEX uk_c_ai_bbp_admin_active", "'ROLE004', 'EMR_QC_REVIEWER', '门诊病历质控员'",
                "'ROLE005', 'INPATIENT_QC_REVIEWER', '住院病历质控员'")
                .containsOnlyOnce("'ROLE004'").containsOnlyOnce("'EMR_QC_REVIEWER'")
                .containsOnlyOnce("'ROLE005'").containsOnlyOnce("'INPATIENT_QC_REVIEWER'");
            String grantIndex = sql.substring(sql.indexOf("CREATE UNIQUE INDEX uk_c_ai_bbp_admin_active"));
            assertThat(grantIndex.substring(0, grantIndex.indexOf(';'))).as(dialect)
                .contains("tenant_id", "org_id", "bbp_user_id", "role_code");
        }
    }

    private static final String[] TABLES = new String[]{
        "c_ai_emr_qc_record", "c_ai_emr_qc_finding", "c_ai_emr_qc_task", "c_ai_emr_qc_review_log"
    };

    @Test
    void allBaselinesContainTheFourEmrQcTablesWithoutUpgradeScripts() throws Exception {
        for (String dialect : new String[]{"oracle", "gaussdb", "gbase-postgresql"}) {
            Path dir = Paths.get("src/main/resources/sql", dialect);
            String sql = read(dir.resolve("init.sql"));
            for (String table : TABLES) {
                assertThat(sql).contains("CREATE TABLE " + table + " (");
                assertThat(sql).contains("COMMENT ON TABLE " + table + " ");
            }
            assertThat(sql).contains("CREATE INDEX idx_c_ai_emr_qc_record_org ON c_ai_emr_qc_record (tenant_id, id_org, analyzed_at)");
            assertThat(sql).contains("CREATE UNIQUE INDEX uk_c_ai_emr_qc_record_active ON c_ai_emr_qc_record (");
            assertThat(sql).contains("CREATE INDEX idx_c_ai_emr_qc_finding_record ON c_ai_emr_qc_finding (id_qc_record, id_analysis)");
            assertThat(sql).contains("CREATE UNIQUE INDEX uk_c_ai_emr_qc_finding_active ON c_ai_emr_qc_finding (");
            assertThat(sql).contains("CREATE INDEX idx_c_ai_emr_qc_task_creator ON c_ai_emr_qc_task (tenant_id, id_org, created_by, status, insert_time)");
            assertThat(sql).contains("CREATE INDEX idx_c_ai_emr_qc_review_org ON c_ai_emr_qc_review_log (tenant_id, id_org, insert_time)");
            assertThat(sql).contains("THEN tenant_id END", "c_ai_emr_qc_review_log.tenant_id", "c_ai_emr_qc_task.tenant_id");
            assertThat(read(dir.resolve("README.md")))
                .contains(TABLES[0], TABLES[1], TABLES[2], TABLES[3], "tenant_id", "EMR_QC_REVIEWER", "INPATIENT_QC_REVIEWER");
            try (DirectoryStream<Path> upgrade = Files.newDirectoryStream(dir, "upgrade_*.sql")) {
                assertThat(upgrade.iterator().hasNext()).isFalse();
            }
        }
    }

    @Test
    void baselinesPersistEncryptedIdentifiersAndProgressItems() throws Exception {
        for (String dialect : new String[]{"oracle", "gaussdb", "gbase-postgresql"}) {
            String sql = read(Paths.get("src/main/resources/sql", dialect).resolve("init.sql"));
            assertThat(sql).contains("patient_name_masked", "id_card_masked", "content_hash");
            assertThat(sql).contains("当前结果来源：ai、manual或proxy_refill（代配药免质控）");
            assertThat(read(Paths.get("src/main/resources/sql", dialect).resolve("README.md"))).contains("proxy_refill", "无需新增表/字段");
            assertThat(sql).contains("record_ids_json", "items_json", "processed_count", "succeeded_count", "failed_count");
            assertThat(sql).contains("operator_id", "request_id", "result_status");
            String qcSchema = sql.substring(sql.indexOf("CREATE TABLE c_ai_emr_qc_record ("), sql.indexOf("CREATE TABLE c_ai_ipqc_revision ("));
            assertThat(qcSchema).contains("patient_name ", "id_card_encrypted", "archives_encrypted", "snapshot_complete", "phis_create_time", "doctor_user_id", "idx_c_ai_emr_qc_search");
            assertThat(qcSchema).doesNotContain("html_content", "xml_content", "id_card ");
        }
    }

    @Test
    void gaussdbFollowsPostgresTypesAndOracleKeepsVarchar2() throws Exception {
        String oracle = read(Paths.get("src/main/resources/sql/oracle/init.sql"));
        String gaussdb = read(Paths.get("src/main/resources/sql/gaussdb/init.sql"));
        assertThat(oracle).contains("content_hash         VARCHAR2(64) NOT NULL", "dimensions_json      CLOB");
        assertThat(gaussdb).contains("content_hash         VARCHAR(64) NOT NULL", "dimensions_json      TEXT");
        assertThat(gaussdb).doesNotContain("VARCHAR2");
    }

    @Test
    void baselinesPersistFindingDeductionsAndIgnoreStateForNineDimensions() throws Exception {
        for (String dialect : new String[]{"oracle", "gaussdb", "gbase-postgresql"}) {
            Path dir = Paths.get("src/main/resources/sql", dialect);
            String sql = read(dir.resolve("init.sql"));
            assertThat(sql).contains("九维度评分JSON，score为维度得分、weight为维度满分，满分合计100");
            assertThat(sql).contains("COMMENT ON COLUMN c_ai_emr_qc_record.finding_count IS '未忽略问题数'");
            assertThat(sql).contains("COMMENT ON COLUMN c_ai_emr_qc_record.high_severity_count IS '未忽略高严重度问题数'");
            assertThat(sql).contains("COMMENT ON COLUMN c_ai_emr_qc_finding.deduction IS '单条问题扣分'");
            assertThat(sql).contains("COMMENT ON COLUMN c_ai_emr_qc_finding.ignored IS '人工忽略标记，忽略项保留明细但不计入有效问题统计'");
            assertThat(read(dir.resolve("README.md"))).contains("9 维度评分", "满分合计 100", "`deduction`", "`ignored`");
        }
        String oracle = read(Paths.get("src/main/resources/sql/oracle/init.sql"));
        String gaussdb = read(Paths.get("src/main/resources/sql/gaussdb/init.sql"));
        assertThat(oracle).contains("deduction       NUMBER(5) DEFAULT 0 NOT NULL", "ignored         NUMBER(1) DEFAULT 0 NOT NULL");
        assertThat(gaussdb).contains("deduction       INTEGER DEFAULT 0 NOT NULL", "ignored         BOOLEAN DEFAULT FALSE NOT NULL");
    }

    private String read(Path path) throws Exception {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }
}
