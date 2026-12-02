# 华为云成分分析整改清单

依据 2026-12-01 对 `pcie-server-0.2.0-SNAPSHOT.jar` 的扫描，服务端基线为白云 `7b35768`。华为云报告第 4 章列出 10 个组件的 51 个 CVE，其中超危 7 个、高危 23 个、中危 19 个、低危 2 个。以下编号与 PDF 对应。

服务端最低运行版本为 Java 17。Spring Boot 统一管理 Spring、Jackson 2、SnakeYAML、Logback 和 Netty，Tomcat 的内嵌模块统一指定版本。依赖调整适用于默认包和 GBase 包。GBase 厂商驱动按原 profile 单独打包。

## Tomcat　9.0.83 → 11.0.29

| 报告编号 | 漏洞 | 等级 | 处置依据 |
| --- | --- | --- | --- |
| 4.1.1.1 | [CVE-2024-54677](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.2) | 中危 | Tomcat 11 修复版为 11.0.2。 |
| 4.1.1.2 | [CVE-2024-23672](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.0-M17) | 中危 | Tomcat 11 修复版为 11.0.0-M17。 |
| 4.1.1.3 | [CVE-2025-46701](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.7) | 高危 | Tomcat 11 修复版为 11.0.7。 |
| 4.1.1.4 | [CVE-2024-24549](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.0-M17) | 高危 | Tomcat 11 修复版为 11.0.0-M17。 |
| 4.1.1.5 | [CVE-2024-34750](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.0-M21) | 高危 | Tomcat 11 修复版为 11.0.0-M21。 |
| 4.1.1.6 | [CVE-2024-38286](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.0-M21) | 高危 | Tomcat 11 修复版为 11.0.0-M21。 |
| 4.1.1.7 | [CVE-2025-31650](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.6) | 高危 | Tomcat 11 修复版为 11.0.6。 |
| 4.1.1.8 | [CVE-2025-48976](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.8) | 高危 | Tomcat 11 修复版为 11.0.8。Tomcat 同步了内置 FileUpload 的修复。 |
| 4.1.1.9 | [CVE-2025-48988](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.8) | 高危 | Tomcat 11 修复版为 11.0.8。 |
| 4.1.1.10 | [CVE-2025-49125](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.8) | 高危 | Tomcat 11 修复版为 11.0.8。 |
| 4.1.1.11 | [CVE-2025-52434](https://www.cve.org/CVERecord?id=CVE-2025-52434) | 高危 | 该编号涉及 Tomcat 9 及更早系列的 APR/Native 连接器，Tomcat 11 已移除该连接器。 |
| 4.1.1.12 | [CVE-2025-52520](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.9) | 高危 | Tomcat 11 修复版为 11.0.9。 |
| 4.1.1.13 | [CVE-2025-53506](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.9) | 高危 | Tomcat 11 修复版为 11.0.9。 |
| 4.1.1.14 | [CVE-2025-49124](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.8) | 高危 | Tomcat 11 修复版为 11.0.8。 |
| 4.1.1.15 | [CVE-2024-50379](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.2) | 超危 | Tomcat 11 修复版为 11.0.2。 |
| 4.1.1.16 | [CVE-2024-52316](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.0) | 超危 | Tomcat 11 修复版为 11.0.0。 |
| 4.1.1.17 | [CVE-2024-56337](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.2) | 超危 | Tomcat 11 修复版为 11.0.2。Java 17 使用默认的关闭状态，显式配置 `sun.io.useCanonCaches` 时须为 `false`。Java 21 起已移除该缓存。 |
| 4.1.1.18 | [CVE-2025-24813](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.3) | 超危 | Tomcat 11 修复版为 11.0.3。 |
| 4.1.1.19 | [CVE-2025-31651](https://tomcat.apache.org/security-11.html#Fixed_in_Apache_Tomcat_11.0.6) | 超危 | Tomcat 11 修复版为 11.0.6。 |

## Spring Framework　5.3.31 → 7.1.0

| 报告编号 | 漏洞 | 等级 | 处置依据 |
| --- | --- | --- | --- |
| 4.2.1.1 | [CVE-2025-22233](https://spring.io/security/cve-2025-22233/) | 低危 | 公告列出的 6.2 修复版为 6.2.7。 |
| 4.2.1.2 | [CVE-2024-38808](https://spring.io/security/cve-2024-38808/) | 中危 | 受影响的 5.3 系列已退出依赖树。 |
| 4.2.1.3 | [CVE-2024-38809](https://spring.io/security/cve-2024-38809/) | 中危 | 6.1 修复版为 6.1.12。 |
| 4.2.1.4 | [CVE-2024-38820](https://spring.io/security/cve-2024-38820/) | 中危 | 6.1 修复版为 6.1.14。 |
| 4.2.1.5 | [CVE-2024-38828](https://spring.io/security/cve-2024-38828/) | 中危 | 公告影响范围为 5.3.41 及更早版本。 |
| 4.2.1.6 | [CVE-2024-38816](https://spring.io/security/cve-2024-38816/) | 高危 | 6.1 修复版为 6.1.13。 |
| 4.2.1.7 | [CVE-2024-38819](https://spring.io/security/cve-2024-38819/) | 高危 | 6.1 修复版为 6.1.14。 |
| 4.2.1.8 | [CVE-2024-22243](https://spring.io/security/cve-2024-22243/) | 高危 | 6.1 修复版为 6.1.4。 |
| 4.2.1.9 | [CVE-2024-22259](https://spring.io/security/cve-2024-22259/) | 高危 | 6.1 修复版为 6.1.5。 |
| 4.2.1.10 | [CVE-2024-22262](https://spring.io/security/cve-2024-22262/) | 高危 | 6.1 修复版为 6.1.6。 |
| 4.2.1.11 | [CVE-2016-1000027](https://www.cve.org/CVERecord?id=CVE-2016-1000027) | 超危 | Spring 6 起移除 HTTP Invoker。核对包内没有 `HttpInvokerServiceExporter`。 |

## SnakeYAML　1.30 → 2.7

| 报告编号 | 漏洞 | 等级 | 处置依据 |
| --- | --- | --- | --- |
| 4.3.1.1 | [CVE-2022-38750](https://www.cve.org/CVERecord?id=CVE-2022-38750) | 中危 | 升级 YAML 集合嵌套处理。 |
| 4.3.1.2 | [CVE-2022-38749](https://www.cve.org/CVERecord?id=CVE-2022-38749) | 中危 | 升级 YAML 解析器的递归处理。 |
| 4.3.1.3 | [CVE-2022-38751](https://www.cve.org/CVERecord?id=CVE-2022-38751) | 中危 | 升级 YAML 集合节点构造处理。 |
| 4.3.1.4 | [CVE-2022-38752](https://www.cve.org/CVERecord?id=CVE-2022-38752) | 中危 | 升级嵌套集合的深度约束。 |
| 4.3.1.5 | [CVE-2022-41854](https://www.cve.org/CVERecord?id=CVE-2022-41854) | 中危 | 升级递归深度处理。 |
| 4.3.1.6 | [CVE-2022-25857](https://www.cve.org/CVERecord?id=CVE-2022-25857) | 高危 | 升级嵌套集合限制。 |
| 4.3.1.7 | [CVE-2022-1471](https://www.cve.org/CVERecord?id=CVE-2022-1471) | 超危 | 使用 2.x 的安全加载默认行为。 |

## Logback　1.2.12 → 1.6.6

| 报告编号 | 漏洞 | 等级 | 处置依据 |
| --- | --- | --- | --- |
| 4.4.1.1 | [CVE-2024-12801](https://logback.qos.ch/news.html) | 低危 | 越过 1.5.13 修复版本。 |
| 4.4.1.2 | [CVE-2024-12798](https://logback.qos.ch/news.html) | 中危 | 越过 1.5.13 修复版本。 |
| 4.4.1.3 | [CVE-2023-6378](https://logback.qos.ch/news.html) | 高危 | 移除受影响的 1.2.12，core 和 classic 同步更新。 |
| 4.4.1.4 | [CVE-2023-6481](https://logback.qos.ch/news.html) | 高危 | 移除受影响的 1.2.12，core 和 classic 同步更新。 |

## Netty　4.1.101.Final → 4.2.20.Final

| 报告编号 | 漏洞 | 等级 | 处置依据 |
| --- | --- | --- | --- |
| 4.5.1.1 | [CVE-2024-29025](https://github.com/netty/netty/security/advisories/GHSA-5jpm-x58v-624v) | 中危 | HTTP 表单解码修复已进入新版。 |
| 4.5.1.2 | [CVE-2024-47535](https://github.com/netty/netty/security/advisories/GHSA-xq3w-v528-46rv) | 中危 | 统一更新 netty-common 与传输模块。 |
| 4.5.1.3 | [CVE-2025-25193](https://github.com/netty/netty/security/advisories/GHSA-389x-839f-4rhx) | 中危 | 统一更新 netty-common 与平台探测逻辑。 |
| 4.5.1.4 | [CVE-2025-24970](https://github.com/netty/netty/security/advisories/GHSA-4g8c-wm8x-jfhw) | 高危 | 统一更新 TLS handler 与传输模块。 |

## Commons Compress　1.25.0 → 1.28.0

| 报告编号 | 漏洞 | 等级 | 处置依据 |
| --- | --- | --- | --- |
| 4.6.1.1 | [CVE-2024-25710](https://commons.apache.org/proper/commons-compress/security.html) | 中危 | 超出 1.3 至 1.25.0 的受影响范围。 |
| 4.6.1.2 | [CVE-2024-26308](https://commons.apache.org/proper/commons-compress/security.html) | 中危 | 超出 1.21 至 1.26.0 之前的受影响范围。 |

## Apache POI　5.2.5 → 5.5.1

| 报告编号 | 漏洞 | 等级 | 处置依据 |
| --- | --- | --- | --- |
| 4.7.1.1 | [CVE-2025-31672](https://poi.apache.org/security.html) | 中危 | POI、OOXML、OOXML Lite 同步升级，包含 5.4.0 的重复 ZIP 条目校验。 |

## Jackson Core　2.13.5 → 2.21.8

| 报告编号 | 漏洞 | 等级 | 处置依据 |
| --- | --- | --- | --- |
| 4.8.1.1 | [CVE-2025-52999](https://www.cve.org/CVERecord?id=CVE-2025-52999) | 高危 | Jackson 2 BOM 对齐 core 与 databind，采用包含输入深度约束的版本。 |

## MyBatis-Plus　3.5.5 → 3.5.19

| 报告编号 | 漏洞 | 等级 | 处置依据 |
| --- | --- | --- | --- |
| 4.9.1.1 | [CVE-2024-35548](https://baomidou.com/reference/about-cve/) | 中危 | 升级至 3.5.6 之后的 Boot 4 starter。维护方对编号有异议。项目查询使用后端 SQL 结构和参数绑定。 |

## MySQL Connector/J　8.0.33 → 移除

| 报告编号 | 漏洞 | 等级 | 处置依据 |
| --- | --- | --- | --- |
| 4.10.1.1 | [CVE-2023-22102](https://www.cve.org/CVERecord?id=CVE-2023-22102) | 高危 | 删除唯一使用该驱动的说明书检索、详情接口与专用连接池，成品移除驱动。 |

## 信息泄露和编译选项

| 原报告检查项 | 数量 | 核对与处置 |
| --- | ---: | --- |
| 硬编码密码 | 24 | 7 条是项目 profile 的非空数据库口令默认值，改为部署注入。另 7 条是项目环境变量引用或空默认值，其中说明书配置随功能删除。10 条位于第三方消息资源、包内 POM 等文件。 |
| IP 地址 | 26 | 报告路径分别落在 Oracle JDBC（23）、Bouncy Castle（2）及 Tomcat（1）的第三方资源。项目所有主库地址、账号和 AES 密钥同步改为部署注入。 |
| Git 地址 | 142 | 报告展示的 100 条均位于第三方 JAR。其余 42 条未提供路径，需复扫取得明细。 |
| SP、FS、Ftrapv、Strip | 各 1 | 4 项均指向 Netty 的同一份 Linux x86_64 epoll 动态库。Maven 排除 native epoll 和当前 HTTP 链路未使用的原生 QUIC，Linux 使用 Java NIO。 |

新建库的管理员种子须由部署方设置首次本地口令。Oracle 新建 schema 使用无认证账号，由 DBA 交互设置数据库口令。旧环境的实际口令轮换及已加密数据的密钥衔接由部署方执行。

## 验收

2026-12-02 在华为云安全工作树使用 Amazon Corretto 17.0.21.1 运行 Maven `clean package`，默认和 `-Pgbase-postgresql` 两次均包含管理端 `npm ci`、Vite 构建与完整 JUnit。每次 702 项，701 项通过，仅显式连接真实 GBase 的 1 项按条件跳过。

| 交付包 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `server/target/pcie-server-0.2.0-SNAPSHOT.jar`（原报告对应默认包） | 81,137,274 | `f82add90bbd42a9a4b66278844c8d43b2e79faf2ff1828836b7708e918df3fec` |
| `server/target/gbase-postgresql/pcie-server-0.2.0-SNAPSHOT.jar`（南大通用专用包） | 81,067,514 | `b2b246075a8d66b740692f3bc039ddbc1758dd1bfca8ddd2b3757d5494158cd4` |

- 逐行比对原 PDF 的 51 组报告编号与 CVE。两个成品各含 117 个内嵌依赖，除数据库驱动外的 116 个 JAR 逐字节摘要一致。9 组组件的实际包名和版本均与上表一致。另将其中 33 个组件文件与 Maven Central 发布摘要对照，28 个使用 SHA-256、5 个使用发布方提供的 SHA-1，全部匹配。
- 逐个打开内嵌 JAR 检查 Maven 元数据、HTTP Invoker 导出器、MySQL 驱动类和旧 epoll 动态库，并核对项目类、9 份配置、3 套管理员种子、管理端入口与 4 个资源。报告所列旧版本、说明书实现和目标原生库均已移除。默认包包含 openGauss 6.0.3-og。GBase 专用包内的厂商驱动 SHA-256 为 `7d9343fa86a0446eff4b1af0ce845f5509b1e78ea6934e8e37d07e4984700a2b`。
- 合成 HTTP 集成验证通过嵌入式 Tomcat 和真实设备签名过滤器发起请求。访问旧说明书路径时，缺少令牌收到 401，有效 P-256 签名的检索和详情请求均收到 404。相同设备访问保留的机构知识集合接口收到 200，生产 WebClient 可解码 liveness 响应。数据库使用测试替身，真实库 readiness 与现场接入另验。
- 客户端基线为白云 `534a044`。Yarn Classic 类型检查、241 个测试文件的 1,882 项单测及生产构建全部通过，覆盖知识库页签与治疗卡的现有行为。

华为云对新二进制的复扫待执行，请以默认包的完整 SHA-256 关联平台结果。报告未展开的 42 条 Git 地址明细及现场数据库联调仍待核对。
