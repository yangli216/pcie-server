# PCIE Server 项目 Harness

继承工作区与本项目 AGENTS.md；架构和接口以 ARCHITECTURE.md、API.md 为准。跨仓协作遵循 ../development-harness/HARNESS.md。

## 执行顺序

1. 检查工作树并保留现有修改；阅读涉及模块的规则、架构、真实调用及字段契约。
2. 先更新文档，再实现接口、服务和对应测试；涉及数据库则同步各方言初始化基线。
3. 按[改动风险](../TESTING_STRATEGY.md#1-默认门槛)选范围。L1/L2 纯 Java 且不依赖管理端资源时，可用[定向命令](../TESTING_STRATEGY.md#定向命令示例)只跑相关测试类。涉及管理端联动或静态资源的 Maven 验证保留安装与构建。L3 跑治理脚本和完整 `mvn -f server/pom.xml test`。阻塞时区分环境、既有失败和本次变更，报告替代验证及未完成项。
4. 按“契约 -> 实现 -> 验证 -> 未完成的部署/联调”交付；不自动发布或修改生产配置。

管理端改动可在 `server/src/main/admin` 用 `node --test test/inpatientQc.test.mjs` 或 `node --test test/outpatientEmrTemplateMaintenance.test.mjs` 定向验证，复用已安装依赖。完整 Maven test/package 已运行 `npm test`，不重复手跑。测试通过 Vite 加载组件并使用合成请求，禁用 WebSocket 监听。

共享契约副本由[冻结检查](../development-harness/ENGINEERING_GOVERNANCE.md#校验和冻结)核对。

默认合成测试不传 `-Dpcie.integration`。真实 JDBC 仅在本轮授权后按[药品说明书](README.md#药品说明书数据源)或[GBase](deploy/gbase-postgresql/README.md#验证顺序)的单条命令运行。测试 JVM 同时要求目标名称和对应环境开关，目标默认未设置，不写入配置文件、全局 Maven 参数或 CI。联调确认指定用例确实运行，跳过不算通过。

## 南大通用 PostgreSQL

- 日常数据库变更按 L3。默认 Maven 测试覆盖方言、分页、配置、Schema、逻辑删除的实际 Mapper SQL 与诊断统计，不需要厂商介质或真实数据库。
- 厂商构建使用 `gbase-postgresql` profile。按[驱动和构建说明](deploy/gbase-postgresql/README.md)核对 JAR 原件摘要、SPI 与本机别名，不覆盖官方缓存。检查 `server/target/gbase-postgresql/` 内测试报告、管理端资源、驱动摘要及无混包。厂商产品和 openGauss 分别验证。
- 仅在授权的联调中核对 JDBC URL、实际产品版本和兼容模式。原现场为模式 A，不自动切换为 PG。初始化只限明确授权的隔离空 schema，不重建既有表。按专题验证 readiness、登录、合成 CRUD 与签名、统计与导出、浏览器展示，最后只停用本轮合成对象并列出剩余审计记录。历史环境结论见[现场记录](deploy/gbase-postgresql/README.md)。

## WeKnora 知识检索

知识服务协议变化时先维护跨仓设计和机器契约，再更新受影响的服务端实现及桌面消费。按影响选择 KnowledgeCatalogServiceTest、WeKnoraKnowledgeProviderTest 和 KnowledgeRetrievalIntegrationTest。批准、机构、签名和供应商出站边界变化执行 L3，包含管理端构建。部署步骤与DRAFT清单位于deploy/weknora；资料批准、原库对照和真实调用独立验收，禁止以Fake测试通过启用正式生成。

本地供应商协议回归用 v0.8.2 的整数 `match_type` 作为默认 Fake 报文，覆盖官方枚举转字符串、旧文本标识兼容和非法类型拒绝。真实召回另在已授权联调中验证签名检索与桌面来源展示。

本机 WeKnora 使用 `deploy/weknora/compose.local.yaml` 与 `.local/runtime.env`，项目名固定 `pcie-weknora-local`。配置生成、校验、启动和停止命令见部署 README；不使用全局清理命令，不停止其他项目或绑定既有服务端端口。

已授权的真实本机接入使用该目录 `.local/pcie-connection.properties` 与 `.local/pcie-catalog.json`，通过 Spring additional-location 加载；先核对 IDE 实例的 profile 和连接来源。仅以明确标注的非医学合成资料验收实际索引、片段哈希、设备签名及页面原文。运行模型与登录未完成时保留准备结果；默认单测仍用 Fake，上游凭据不进入日志或桌面端。

## 打包与部署

本仓治理检查执行 `python3 scripts/check-governance.py`。JAR 构建需要 Git 和 Python 3，Maven 仅从同一干净提交出包。启动源码使用 `mvn -f server/pom.xml spring-boot:run` 及已授权的配置。JAR 源版本以 `server/pom.xml` 为准；正式版本使用 Maven release 插件，`pushChanges=false`，推送与切换按授权执行。仅调整开发版本可使用 `versions:set`；验证正式操作使用干净工作树上的 `release:prepare -DdryRun=true` 和 `release:clean`。

萧山发布通过 `scripts/publish-xiaoshan.sh` 构建干净源码，固定环境映射并校验 JAR 管理端入口与资源。部署目录的私有 `service.env` 由运行用户持有、权限 600。改动时跑 `python3 scripts/test_publish_xiaoshan.py` 和 `python3 scripts/test_package_source.py`。现场另验 readiness 和管理端入口。

## 分段 ASR

新增语音模式/时长保留在既有 JSON 配置中，DTO、列表与 bootstrap 分别验证；后台按影响验证，打包验收仍执行标准 Maven package，不连接真实库。管理端保留 Vue 2 Options API，将语音模式字段拆为 SpeechTranscriptionFields；真实保存、合成组件预览与麦克风/模型验证分别留证，配置值预览不算实库保存。生产配置组件的临时预览位于私有部署目录，不作为后台鉴权替代入口。

## 白云 BBP 认证与授权

按 [接入验收](docs/baiyun-bbp.md#验收) 运行 L3。核对登录到质控的原会话、同人门诊和住院分别授权及单项撤销、受限账号接口并集、管理端落点及三方言角色基线。真实 BBP、PHIS、数据库和医学验收分开记录。

## 住院病历质控

按[专题验收清单](docs/inpatient-qc.md#验收)验证，模拟与现场分别记录。定向测试匹配 `InpatientQc*Test`、`Phis*Test`、`BbpAuthServiceTest`，验证真实模式到本机替身的 PHIS 和 AI 传输、模型证据、模拟传输和 HTTP 请求、会话身份、目录完整性、正文归属及文书变更，涉及授权、临床计分和 SQL 执行 L3。关闭时不查询新增表。不得以模拟判读验证临床准确性。住院持久化以模拟 JDBC 覆盖跨实例对象重建、并发、任务恢复和事务失败路径，三方言做 SQL 静态契约验证。

## 门诊病历质控

按[门诊验收](docs/outpatient-qc.md#验收)与住院联合执行 L3，保留完整管理端构建、测试及 Java 回归。默认不接真实 PHIS、AI 或数据库。
