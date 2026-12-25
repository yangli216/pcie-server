# 南大通用 PostgreSQL 候选初始化基线

`init.sql` 从本分支当前 GaussDB PG 业务结构建立，独立维护；覆盖当前实体、索引/唯一约束、注释与种子。仅在已核实产品、兼容模式和驱动的隔离空 schema 执行，首错即停；目标 database/schema/user 由 DBA 准备，不在应用启动时自动执行。现有测试库对象不自动迁移、删除或重建。

标记数据与其他种子统一位于全部 DDL 之后。SQL 使用 `VARCHAR/TEXT/NUMERIC/TIMESTAMP`、`CURRENT_TIMESTAMP` 和表达式唯一索引，空字符串与 NULL、中文长度、日期精度、索引 NULL 及事务语义仍须用目标产品实测。它不是 Informix/gbasedbt 的 `sql/gbase8s` 基线，也不将普通 openGauss 结果视作验收。

住院病历日志基线包含 `c_ai_inpatient_emr_log` 与 `c_ai_inpatient_emr_log_event`，其列、非空约束、外键、注释和 7 个索引与当前 GaussDB PG 基线保持一致；轮次、事件 ID 与事件序号分别由唯一索引约束。该完整初始化基线不自动迁移已存在的测试库对象，也不新增 GBase 现场迁移脚本。

连接与显式验证命令、驱动来源和未完成项目见 [`deploy/gbase-postgresql/README.md`](../../../../../../deploy/gbase-postgresql/README.md)。默认 schema 回归检查实体（含继承列）、定向更新 DDL 覆盖、对象唯一及种子顺序；静态通过不代替真实空库执行。

门诊模板版本行保存字段书写配置、启停状态和修订号。既有快照按启用、修订 0 读取。现场增列由 DBA 对照本目录初始化基线执行。

已有快照表的五个字段策略列可按需使用同目录的 [update_outpatient_emr_field_policy.sql](update_outpatient_emr_field_policy.sql) 增补。该脚本仅增加列，历史版本从启用、修订号 0 开始。

住院质控评分标准修订表 `c_ai_ipqc_revision` 按 BBP 租户、机构、评分表版次和修订号追加，保存核对要求和机构补充，不存病历。住院结果版本、复核操作、任务和执行快照分别存于 `c_ai_ipqc_result`、`c_ai_ipqc_review_log`、`c_ai_ipqc_task` 和 `c_ai_ipqc_execution`。按租户、机构及运行模式隔离。存量库启用住院质控前由 DBA 对照本基线建表并核对索引和密钥。

门诊质控使用 `c_ai_emr_qc_record`、`c_ai_emr_qc_finding`、`c_ai_emr_qc_task`、`c_ai_emr_qc_review_log`。9 维度评分满分合计 100，问题保留 `deduction` 和 `ignored`。代配药使用来源值 proxy_refill，在本基线上无需新增表/字段。白云结果、任务和审计含 tenant_id，存量库启用前须由 DBA 核对历史租户归属及唯一索引。没有新增授权角色或种子。

BBP 普通人员通过 `c_ai_bbp_admin_grant` 按租户、机构、用户和角色授权。`init.sql` 在原有角色外包含 `ROLE004`（`EMR_QC_REVIEWER`，门诊病历质控员）和 `ROLE005`（`INPATIENT_QC_REVIEWER`，住院病历质控员）。两项可分别授予同一人，均无自动授权。已有库由 DBA 核对角色编码、主键及授权表索引后按差异补齐，不重复初始化。
