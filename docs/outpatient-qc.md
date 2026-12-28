# 白云门诊病历质控

部署开关与[BBP 统一登录](baiyun-bbp.md)独立。白云默认 local，本地账号不能查询 PHIS。切换 bbp 并启用相应质控后，真实取数逐次核对原登录的租户、机构、人员、角色和有效 tk。

迁移来源为 pcie-server 的 [main 3add9c1](https://github.com/yangli216/pcie-server/tree/3add9c1d8bb83721b2e2a61c10ecafa842bee65d/server/src/main/java/com/regionalai/floatingball/server/modules/emrqc)。保留 v16 九维度评分、代配药处理、主诉和过敏史规则、辅助检查、人工复核、批量任务及日志。仅手动发起质控。查询、翻页和预览不启动判读，不写回 PHIS。

## 入口和范围

- 从「临床业务 → 门诊病历质控」进入 `/emr-qc`。筛选、列表、分页、详情、单份判读、复核及批量进度沿用 main 的界面。工作台占满内容区，在表格内或详情的正文、结果面板内滚动。批量任务显示进度条和逐份处理情况。
- 从「日志审计 → AI 门诊病历质控日志」进入 `/emr-qc-logs`，复用只读详情面板。会话变化清空菜单开关。住院仍由「临床业务 → 住院病历质控」的 `/inpatient-qc` 和独立的真实、模拟开关控制。
- 门诊工作台和只读日志限 BBP 系统管理员、机构管理员及门诊病历质控员（`EMR_QC_REVIEWER`）。校验原会话、租户、机构、用户、角色和有效 tk。机构名称及操作人取自当前身份。住院质控单独授权，兼任两类质控员时可使用两个工作台。科室和角色显示名取自已绑定的 BBP 角色，缺失时留空。
- 门诊工作台只访问登录租户和机构。系统管理员仅可在只读日志中跨本租户机构查询，机构管理员和门诊质控员日志同时限制平台机构和 HIS 机构。日志详情与门诊当前页用独立的会话文书清单。批量任务按租户、机构、操作人隔离，执行时复核原登录会话。上游授权独立生效。门诊再次查询时清除上一页文书清单，历史快照同时按平台机构和 HIS 机构过滤。批量失败仅保存错误码和对应提示，避免底层异常原文进入任务结果。
- PHIS 门诊使用 `idApp="42"`、历史查询、医生候选和单份原文预览，正文按章节读取，HTML 用 jsoup 1.23.2 清理并脱敏。住院目录和正文使用 `idApp="41"` 及三步门面协议。两者不互用评分、文书缓存或结果。见[住院契约](inpatient-qc.md#住院取数契约)。

### 章节为空的门诊文书

结构有效但排除页眉、隐藏及空值后没有可用章节时，详情和只读日志仍返回已有字段及经清理、脱敏的 HTML 预览。返回 `sections=[]`、`canAnalyze=false`、`contentNotice` 提示原因，正常有章节时可评。预览可能只有表头，不能证明有书写内容。单份、批量执行及手工复核在原文核验时返回 `EMR-QC-NO-CONTENT`，不复用旧评分、不调用模型、不写新评分。上游错误、归属冲突和非法结构仍单独报错，不展示隐藏字段。

## 本机合成验收

[联合预览](inpatient-qc.md#独立本机预览)使用同一个模拟账号，门诊替换 PHIS、模型、配置和数据库，住院保留固定样例。可核对两套菜单、文书范围、手动判读、复核和日志。测试入口仅在测试类路径内。

## 接口

门诊请求使用原管理端 Bearer。以下路径以 `/admin/api/emr-qc` 为前缀。

| 请求 | 结果 |
| --- | --- |
| GET /session | enabled、available、ruleVersion、机构及会话状态。关闭时只返回不可用状态，不查询业务表 |
| GET /doctors | 当前机构可选医生 |
| GET /records | dateFrom、dateTo、patientName、idCard、doctorUserId、deptName、recordStatus、qcStatus、current、size。实时查询保留历史分数，已质控列表按库内快照查询。快照需重新核实原文 |
| GET /records/{idMedrecdoc} | 当前列表内的病历、章节、清理后的预览、有效性和既有结果 |
| POST /records/{idMedrecdoc}/analyze | 可传 force。九维度合计 100 分，原文或规则变化后重新计算。代配药命中时标记 proxy_refill，跳过 AI |
| PUT /records/{idMedrecdoc}/review | 复核原分析版本、问题、扣分和原因，冲突或免评结果拒绝覆盖 |
| POST /tasks | 传 recordIds 和 force，返回任务编号与进度 |
| GET /tasks/latest 或 /tasks/{taskId} | 仅本人的任务和逐份处理结果 |

文书、任务及日志编号未命中授权范围时返回 HTTP 404 和 EMR-RECORD-NOT-FOUND，不能按任意编号读取其他会话的病历。

日志独立前缀 `/admin/api/emr-qc-logs`。GET 根路径按日期、区域、机构、病人、分数及分页条件过滤。GET /options 返回可选机构，GET /{idQcRecord} 仅查看已授权日志列表内的完整快照。日志不提供质控和复核写入接口。对已匹配的日志资源使用不支持的写入方法时，返回 HTTP 405 和 EMR-QC-405，未匹配的路径返回 404。

## 配置和存储

质控请求关闭思考输出。模型名为 Qwen3 或以 Qwen3- 开头（忽略大小写和路径前缀）时，同时传递 `enable_thinking=false` 与 `chat_template_kwargs.enable_thinking=false`，避免思考文本混入 JSON。其他模型沿用原请求。此项不改变推理超时、返回校验或其他业务的模型配置。

服务端从 application.yml 和环境变量读取，重启后仅对该实例生效。未设置时门诊关闭。沿用白云服务端 BBP 基址、出站防护、凭据与加密配置。门诊按本机构、已知所属区域、全局顺序选用启用的 AI 配置。未找到机构的区域时跳过区域级配置。

| 环境变量 | 默认 | 用途 |
| --- | --- | --- |
| FB_EMR_QC_ENABLED | false | 门诊质控和日志 |
| FB_EMR_QC_CONNECT_TIMEOUT_MS | 3000 | PHIS 只读客户端连接超时，毫秒 |
| FB_EMR_QC_READ_TIMEOUT_MS | 10000 | PHIS 只读客户端读取超时，毫秒 |
| FB_EMR_QC_ANALYSIS_TIMEOUT_SECONDS | 90 | 单份模型请求超时，秒 |
| FB_EMR_QC_MAX_TASK_RECORDS | 50 | 每批最大份数，最多 50 |
| FB_EMR_QC_WORKER_CONCURRENCY | 5 | 并发工作线程数，范围 1 至 5 |

Oracle、GaussDB、GBase PostgreSQL 的 init.sql 包含四张门诊表。结果按租户、机构和文书唯一，问题通过分析编号关联。快照含患者姓名，证件号和档案号加密，保留质控发现与必要摘录，不保存原始病历 HTML、XML、Cookie 或模型凭据。发布新判读结果与成功审计同事务。任务中断恢复沿用单实例实现。功能关闭时不执行任务清理。存量库须由 DBA 对照基线迁移并核准租户归属，应用不会建表或补数据。

## 验收

2026-12-28 白云本机复测。真实 BBP、PHIS 和内网 Qwen3-32B，隔离授权和存储。141 份测试标记文书均可打开，125 份有章节，16 份仅可预览。空章节抽样提交在调用模型前被拒绝。一份有章节文书在修正 Qwen3 模板参数前后分别返回 89 分和 99 分。修正后三次返回均为 99 分，逐次复算和回读一致，后两次另核对送审输入完全相同。需由质控人员复核临床判断，现场持久化和浏览器全流程仍待验证。

运行治理检查与完整 Maven test。合成验证覆盖门诊、住院、账号和机构拒绝、门诊脱敏、规则和结果、复核冲突、批量和日志。现场另验授权账号、PHIS、真实模型、医学结果及各产品数据库，不以合成测试代替。
