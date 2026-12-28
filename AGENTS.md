# PCIE Server 协作规则

遵循[工作区规则](../AGENTS.md)。执行入口见 [HARNESS.md](HARNESS.md)。按任务定位[架构](ARCHITECTURE.md)、[设备及管理 API](API.md)和[需求](PRD.md)的相应章节。设备协议同时核对客户端真实调用。

## 需要保留的设计意图

- 服务端负责签名的远端业务和管理端。本地医疗 Bridge 由桌面项目维护。注册、设备令牌、bootstrap、delta、审计与 AI 的兼容性以实际设备调用为准。
- 设备 ECDSA P-256 校验、HTTP 与实时语音握手、nonce 和机构边界必须保留。本地按[改动风险](../TESTING_STRATEGY.md#1-默认门槛)验证，自动验证入口见 [HARNESS.md](HARNESS.md)。供应商凭据留在服务端，新增 Provider 复用出站防护。
- 保留 Java 包、`floating-ball.*`、`FB_*`、数据库对象和现场服务名。依赖或部署拓扑的调整须有用户授权。
- 修改表结构或运行时 SQL 查[数据库交付规则](docs/database-delivery.md)与对应初始化目录。GBase 各产品、驱动和部署配置的事实及未验事项见 [HARNESS.md](HARNESS.md#南大通用-postgresql)。
- 管理端保持 Vue 2 和随服务端打包的边界；组件、布局及交互查[管理端界面规范](docs/admin-ui-guidelines.md)。
- 知识服务保留批准、机构、版本和片段摘要边界；分段语音保留既有 JSON 配置结构。专题证据见 [HARNESS.md](HARNESS.md)。
- 版本、JAR 和萧山现场执行入口见 [HARNESS.md](HARNESS.md#打包与部署)；线上切换和真实数据库初始化只按本轮授权执行。
