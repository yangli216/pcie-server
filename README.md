# 全医慧助服务端（PCIE Server）

**PCIE — Primary Care Intelligent Expert**

全医慧助服务端是“全医慧助（PCIE）”基层医疗智能全科专家工作站的唯一远程业务后端，负责设备接入、配置引导、AI 与语音代理、知识库代理、审计与统计、客户端版本发布，以及统一托管的管理平台。

## 工程组成

- `server/`：Spring Boot 4.2、Java 17+、MyBatis-Plus 服务端
- `server/src/main/admin/`：Vue 2 + Element UI 管理平台
- `API.md`：桌面端 `/v1/*` 与管理端 `/admin/api/*` 契约
- `ARCHITECTURE.md`：运行架构、数据模型与部署约束

## 项目标识

- 正式名称：全医慧助服务端（PCIE Server）
- 英文说明：Primary Care Intelligent Expert Server
- GitHub 仓库：`yangli216/pcie-server`
- Maven 构建产物：`pcie-server-<version>.jar`

为保持现场部署和既有客户端兼容，Java 基础包 `com.regionalai.floatingball.server`、`floating-ball.*` 配置键、`FB_*` 环境变量、数据库结构及现有 `/data/floating-ball-server-*` 部署目录继续保留。上述标识属于运行契约，不再作为新增用户界面或仓库品牌使用。

## 验证

```bash
mvn -f server/pom.xml test
```

该命令会同时安装并构建内嵌管理端。

## 华为云部署配置

使用 Java 17 或更高版本。为所有运行 profile 在进程环境或部署目录的私有配置中提供主库连接地址、账号、口令和业务加密密钥（`FB_DB_URL`、`FB_DB_USERNAME`、`FB_DB_PASSWORD`、`FB_AES_KEY`）。这些项没有打包默认值。升级旧库时，业务密钥须与已加密数据相匹配。主库口令若曾随旧包分发，应在数据库与部署配置中同步轮换。

## 萧山测试环境发布验证

2026-10-21 已更新 9090 测试环境并在独立 `RBMH_AI_TEST` schema 创建住院病历日志两表。全新构建的 536 项测试无失败（1 项原有跳过），发布脚本 13 项回归通过，readiness、管理端资源及正式环境不变检查通过；详见 [本次发布记录](docs/xiaoshan-testing-deploy-20261021.md)。

## 服务管理与本地运行

萧山测试环境发布：`./scripts/publish-xiaoshan.sh testing`，固定使用 `192.168.204.122:9090` 和 `/data/floating-ball-server-testing`。脚本执行全新 Maven 构建、管理端资源校验、环境独立锁、上传校验及就绪检查；切换失败自动回滚。正式环境需显式指定 `production --confirm-production`。

在目标部署目录维护权限 `600`、归运行用户所有的 `service.env`，使用受信任的 Bash 赋值语法保存 `FB_*` 私有配置。启动脚本会自动加载并导出，重新发布保留此文件；文件不得为符号链接，也不能覆盖固定目录、profile 和端口。配置变更前另行备份，JAR 回滚不会回退此文件。脚本回归：`python3 scripts/test_publish_xiaoshan.py`。

项目提供统一管理脚本 [manage-server.sh](file:///Users/yangl/IdeaProjects/floating-ball-server/scripts/manage-server.sh)：

```bash
# 1. 快速构建前端并启动本地开发服务（前台运行，实时看日志，Ctrl+C 停止）
./scripts/manage-server.sh dev --env development

# 2. 构建前端并启动后台守护服务（默认 test 环境，8080 端口）
./scripts/manage-server.sh start -b --env test

# 3. 单独构建前端管理端（毫秒级 Vite 构建）
./scripts/manage-server.sh build frontend

# 4. 启动前端 Vite 热更开发服务器（独立开发页面）
./scripts/manage-server.sh dev-frontend

# 5. 查看运行状态 / 查看日志 / 停止服务
./scripts/manage-server.sh status --env test
./scripts/manage-server.sh logs --env test
./scripts/manage-server.sh stop --env test
```
