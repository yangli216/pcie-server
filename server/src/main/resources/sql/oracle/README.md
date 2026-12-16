# Oracle 初始化说明

本目录仅用于 Oracle 19c。华为高斯 GaussDB/openGauss PostgreSQL 兼容模式使用 `../gaussdb/init.sql`，修改业务 schema 时需要同步维护两套初始化基线。

Oracle 初始化分两层执行：

1. `bootstrap.sql`
   - 使用 `SYSTEM` 或具备 DBA 权限的账号执行
   - 默认会准备应用 schema：`RBMH_AI / RBMH_AI`
   - 作用：创建业务表空间；在使用独立 schema 时创建业务 schema/user，并授予建表所需权限
2. `init.sql`
   - 必须使用当前应用连接账号登录后执行
   - 当前仓库已切换到安全模式，`application.yml` 不再内置 `FB_DB_URL / FB_DB_USERNAME / FB_DB_PASSWORD` 默认值
   - 作用：创建业务表、索引和默认种子数据
   - 说明：不显式声明 `TABLESPACE`，由当前登录用户/默认表空间决定对象落点；脚本只保留标准 Oracle DDL/DML，避免 `SET/DEFINE` 之类 SQL*Plus 指令在通用客户端里报 `ORA-00922`

## 为什么没有 `CREATE DATABASE`

Oracle 通常不会像 MySQL 一样在应用脚本里直接执行 `CREATE DATABASE`。
在当前项目里：

- 数据库实例 / SID / Service 由 DBA 预先准备
- 应用侧只负责 schema(user) 级初始化

## 推荐执行顺序

### 1. DBA 账号执行

```sql
@bootstrap.sql
```

当前默认目标用户：

- schema/user: `RBMH_AI`
- password: `RBMH_AI`
- tablespace: `FLOATING_BALL_TS`

说明：以上仅是 `bootstrap.sql` 的初始化模板，不代表仓库中的运行时默认连接信息。

如果后续要改回独立业务 schema，再修改 `bootstrap.sql` 中的：

- `v_tablespace_name`
- `v_tablespace_file`
- `v_target_user`
- `v_target_password`

默认模式下，`bootstrap.sql` 会：

1. 创建表空间
2. 创建或复用 `RBMH_AI`
3. 为 `RBMH_AI` 授权并设置默认表空间
4. 由执行人员切换到与 `FB_DB_USERNAME` 一致的 schema 后，再执行 `init.sql`

### 2. 使用当前应用账号执行

```sql
@init.sql
```

`init.sql` 当前是工程交付的权威基线，已包含：

1. `c_ai_config` 的语音独立密钥、服务商扩展加密配置（`provider_config_encrypted`，用于蚂蚁数科 `antdigital-llm` 等需要 AK/SK 与租户参数的服务商）、PMPHAI / Reviewer 服务端托管字段、思考模式、fast model 和检查项目独立审查开关
2. `c_ai_device.device_public_key` 请求签名公钥字段，以及 `register_ip` / `last_seen_ip` 注册与最近访问来源字段
3. 症状模板、住院病历模板字段缓存、门诊模板对原文与解析快照、门诊字段映射覆盖、模板变更日志、辅诊功能事件、安全拒绝日志等业务表；门诊快照只接收正式 HIS Bridge/SDK 分析链路中同一模板的渲染 HTML 与结构定义 JSON，按机构与模板对 hash 去重，只保存两份原文与确定性合并解析结果，不保存患者、病历上下文或生成值；`c_ai_outpatient_emr_tpl_mapping` 只按模板快照与字段 ID 保存管理员覆盖，不修改不可变快照；功能事件的 `cd_doctor` 与 `client_version` 固化医生真实工号和事件发生时客户端版本，用于医生客户端使用情况统计
4. 操作日志、问诊日志、反馈日志、推荐偏好事件和推荐偏好聚合的结构化查询列、语音复盘字段、变更摘要字段和并发唯一索引；其中问诊日志唯一索引只约束尚未结束的 `generated` 记录，同一就诊回写或放弃后再次问诊会保留为新的日志轮次
5. 第三方 ODS 检验检查申请单 `hi_ods_apply`、检验常规报告 `hi_ods_apply_lis_report` 与检查报告 `hi_ods_apply_pacs_report`，用于管理端手工模拟第三方结果回写；不包含未提供结构的 `hi_ods_lis_result` 主表
6. 默认区域 `REGION001`
7. 默认机构 `ORG001`；`c_ai_org.cd_org` 必填，并通过 `uk_c_ai_org_code_active` 保证激活机构编码唯一
8. 默认管理员 `admin`
9. 默认 AI 配置 `CFG001`；DashScope 默认实时模型为 `qwen-audio-3.0-asr-flash-streaming`，实时语音 WebSocket 上游独立保存在 `speech_realtime_url`，自建 FunASR 使用 `speech_provider=funasr-websocket`
10. 脚本末尾显式 `COMMIT`
11. `c_ai_chronic_followup` 保存原 `TcdVisitForm` 高血压/糖尿病融合随访：`id_phr/id_record/sd_visit_kind` 独立检索，`form_data_json` 无损保存强类型 DTO；`request_id` 来自 `X-Request-Id`，在平台机构激活记录内幂等。旧通用列暂留作未发布实验表兼容，不再作为业务请求结构
12. `c_ai_chronic_artifact` 健康处方与年度评估打印留痕快照，固化患者证据截止时间、病种及版本、年度指标、医生确认项和打印医生
13. `c_ai_user_ai_permission` 由 PCIE 保存机构人员 AI 使用权限，BBP/PHIS 只提供人员身份；PHIS 通过独立服务接口按机构和人员标识判权；`c_ai_bbp_admin_grant` 以租户、机构、BBP 稳定用户 ID 和角色编码保存 PCIE 后台 `ORG_ADMIN` / `ORG_ANALYST` 访问授权，和医生 AI 使用权限相互独立；默认角色包含 `SYSTEM_ADMIN`、`ORG_ADMIN` 与 `ORG_ANALYST`

说明：

1. 默认 AI 配置仅用于打通 `register -> bootstrap -> audit` 的启动联调链路
2. 真正的上游 AI 地址、密钥、模型请在删库重建后再通过管理端修改；HTTP 批量转写地址与 `speech_realtime_url` 实时 WebSocket 地址必须分开配置
3. 新建库仍采用“目标 schema 初始化/重建 + 重跑 `init.sql`”；定向保留 `update_his_org_statistics.sql`、`update_chronic_disease_followup.sql`、`update_chronic_disease_artifact.sql` 与 `update_outpatient_emr_template_snapshot.sql`，分别用于补齐 HIS 统计契约、两慢病随访表、打印留痕快照表和门诊模板版本唯一键，不作为通用升级脚本目录
4. 执行 `init.sql` 前请确认当前登录 schema 就是 `RBMH_AI`；脚本本身不再依赖 SQL*Plus 变量做前置校验
5. 区域与机构的 `sd_status` 是启用/停用状态；`fg_active` 只表示逻辑删除/无效记录。管理端统计筛选只统计 `fg_active='1' AND sd_status='1'` 的区域和机构。
## 存量库处理

当前仓库不保留通用 `upgrade_*.sql` 补丁链。各历史补丁仍折叠进 `init.sql`；定向升级文件 `update_his_org_statistics.sql` 还会为功能事件补齐 `cd_doctor`、`client_version` 和使用情况索引。存量功能事件缺失的工号或版本保持 `NULL`，不得用医生内部主键、后台账号或设备当前版本猜测回填。

门诊模板历史解析已存在的库执行 `@update_outpatient_emr_template_snapshot.sql`，把唯一键统一为 `id_org + template_id + template_hash`。脚本只重建索引，不插入、更新或删除任何业务记录；执行期间仍需停止模板快照写入并由 DBA 核验退出码。

该脚本同时清空历史功能事件的 `consultation_id/trace_id/session_id/payload_json`，并按 `feature_code:minimized:v1:event:规范化 id_event` 重建幂等键。执行前必须备份、停止所有服务节点写入、统计候选行数、确认仓库外 SQL/BI 不依赖功能事件 payload，并由 DBA 在维护窗口审核执行。

如果现场库已经存在旧版本业务表，处理原则如下：

1. 能重建的开发/联调环境，先备份必要数据，再清理目标 schema 并执行 `init.sql`
2. 不能重建的生产/准生产环境，由 DBA 基于当前 `init.sql` 与现场库结构生成一次性迁移脚本
3. 一次性迁移脚本必须先清理重复激活数据，再添加唯一索引，例如机构编码、设备编码、设备令牌、反馈最新版、问诊日志未结束轮次等约束
4. 迁移完成后，需要确认 `c_ai_feature_event.cd_doctor`、`c_ai_feature_event.client_version`、`idx_c_ai_feature_event_usage`、`c_ai_schema_migration.feature_event_minimization_v1` 以及原有业务对象均已存在

本次 HIS 机构统计升级必须使用 SQL*Plus 或 SQLcl 以当前应用 schema 执行；脚本首行启用遇错即停，执行器必须检查非零退出码：

```sql
@update_his_org_statistics.sql
```

服务启动与 Actuator `featureEventSchema` readiness 会只读验证功能事件完整列和 `feature_event_minimization_v1` 标记；缺表、缺列、缺标记或权限不足时拒绝启动。探针不验证 `idx_c_ai_feature_event_usage`，该索引仍须由 DBA 在节点入池前确认。

两慢病随访上线到存量库前执行：

```sql
@update_chronic_disease_followup.sql
@update_chronic_disease_artifact.sql
```

## 如果暂时继续使用 `SYSTEM`

如果你刻意要直接用 `SYSTEM` 账号连应用：

1. 同步把运行环境变量中的 `FB_DB_USERNAME / FB_DB_PASSWORD` 改成 `SYSTEM`
2. 把 `bootstrap.sql` 里的 `v_target_user / v_target_password` 改成 `SYSTEM`
3. `bootstrap.sql` 先创建表空间，再自动跳过建用户
4. 直接用 `SYSTEM` 执行 `init.sql`

但这只适合临时开发联调，不建议作为正式部署方案。

## 门诊病历 AI 质控

初始化基线包含 `c_ai_emr_qc_record`、`c_ai_emr_qc_finding`、`c_ai_emr_qc_task` 与 `c_ai_emr_qc_review_log`：

1. `c_ai_emr_qc_record` 按 `id_org + id_medrecdoc` 保存当前机构最近一次质控投影及查询所需基本信息快照；患者姓名可用于机构内查询，身份证号和病案号仅加密保存，不保存病历正文。`snapshot_complete` 区分新旧数据，旧数据不能凭缺失快照重新质控；`content_hash` 用于判断正文变化。2026-10-26 起新增 `result_source / ai_score / ai_analysis_id / reviewed_by / reviewed_by_name / reviewed_at / review_reason`，支持人工调整结果并保留 AI 原始总分与分析 ID；`dimensions_json` 为 9 维度评分（`score` 为维度得分、`weight` 为维度满分，满分合计 100），`finding_count / high_severity_count` 只统计未忽略问题。

已质控列表使用 `idx_c_ai_emr_qc_search`；存量数据缺少快照时以就诊时间近似筛选、显示掩码且不可操作，须重新质控或经授权从 PHIS 回填。旧库应由 DBA 根据初始化基线迁移新增列和索引。
2. `c_ai_emr_qc_finding` 按 `id_analysis + sort_no` 保存一次分析的问题明细，同一分析内唯一；`deduction` 保存单条问题扣分，`ignored` 保存人工忽略状态，忽略项保留明细用于追溯和恢复，但不计入有效问题数及高危数。
3. `c_ai_emr_qc_task` 保存批量质控的机构、创建管理员、`record_ids_json` 与逐份进度 `items_json`，用于进度查询与服务重启后的中断收口。
4. `c_ai_emr_qc_review_log` 仅记录 `view_detail / analyze / batch_analyze` 等操作审计，不落库 Cookie、`tk` 或病历原文。
5. `c_ai_role` 默认种子包含 `EMR_QC_REVIEWER`（门诊病历质控员），用于角色管理展示；普通 BBP 人员的实际后台授权仍写入 `c_ai_bbp_admin_grant`，不通过本地用户角色映射替代。

新库直接执行 `init.sql`。存量库不保留常驻补丁脚本，由 DBA 基于当前 `init.sql` 与现场库结构生成一次性迁移脚本；迁移前需备份，并确认四表、`EMR_QC_REVIEWER` 角色种子、`uk_c_ai_emr_qc_record_active`、`uk_c_ai_emr_qc_finding_active`、`idx_c_ai_emr_qc_record_org`、`idx_c_ai_emr_qc_task_creator`、`idx_c_ai_emr_qc_review_org` 及全部列注释已补齐。质控功能随服务默认启用；仅在需要紧急停用时显式配置 `FB_EMR_QC_ENABLED=false`，默认启用不绕过数据库 schema、BBP 会话或权限校验。

## 住院病历日志

初始化基线包含 `c_ai_inpatient_emr_log` 与 `c_ai_inpatient_emr_log_event`，分别保存每次生成的最新快照及不可变生命周期事件。唯一键覆盖设备/生成UUID、设备/事件UUID、轮次/序号；查询索引覆盖生成时间、HIS机构、患者住院和模板状态。新库执行 `init.sql`。

按用户明确要求，存量库一次性交付 `update_inpatient_emr_logs.sql`。以当前应用账号使用 SQL*Plus / SQLcl 专用会话执行 `@update_inpatient_emr_logs.sql`，遇错非零退出；Oracle 已完成 DDL 不随 ROLLBACK 撤销。执行前必须确认应用 schema、备份并停止应用节点写入；若两表或七个命名索引中任一同名对象存在，脚本在建表前拒绝继续，由 DBA 核对结构，不直接重跑或删除。包含两张表、两主键、一外键、七个命名索引和全部注释，不含历史数据回填。完整步骤及失败恢复见 [迁移说明](../../../../../../docs/inpatient-emr-logs-migration.md)。上线客户端前必须完成建表验证；缺表时日志补传明确失败，不能按成功处理。

2026-11-26 代配药免检（任务116）：复用既有 `result_source` 保存 `proxy_refill`，无需新增表/字段或现场DDL迁移。该来源计100分/零问题，模型、AI原始结果和人工调整字段为空；来源转换须显式SQL NULL更新。当前SQL仅同步来源注释，旧库无需重建。统计另立需求。
