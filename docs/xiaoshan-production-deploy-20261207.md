# 萧山正式环境发布记录（2026-12-07）

用户明确授权“更新到正式环境”。本次仅切换 8080 正式服务，测试环境保持不变。

## 版本与来源

- 入口：http://192.168.204.122:8080/admin/ 。
- 版本：`0.2.0-SNAPSHOT`；基础提交 `d99693c145ed99fff40215189c3278fc9387578b`，包含工作区已有、2026-12-04测试环境已验证的质控日志权限合并改动。SYSTEM_ADMIN、ORG_ADMIN、EMR_QC_REVIEWER可访问，非系统管理员限定平台机构及PHIS机构双键。
- 这些权限改动仍未提交，不能仅以 main 提交号代表本次运行内容。构建前源码差异 SHA-256：`76dbf337cd193454dc9a8c9ca15a78496f1f8a6e89dc3cf0c528709c8189d903`；发布期间源码差异未变。
- 没有创建 Git 提交、正式版本标签或桌面端安装包。
- 发布入口：`SKIP_TESTS=0 bash scripts/publish-xiaoshan.sh production --confirm-production`；脚本重新执行 Maven `clean package`，包括管理端 npm ci/Vite 构建，未复用旧JAR。
- 正式 JAR SHA-256：`2adad50186f025dec079c829c9ddbae4083faf22d81b95956ec18ab16e1c3d89`；本地、上传及最终部署文件一致。正式 PID：`57787`，profile `xiaoshan`。

## 构建与数据库预检

- 发布前与发布脚本内全新构建均成功：944项JUnit，943通过、0失败、0错误、1项既有真实MySQL集成测试跳过。
- 前端质控38/38、导航15/15；发布脚本13/13回归通过。
- 使用正式运行进程的数据库连接配置，只执行零行查询，验证 c_ai_emr_qc_record（39列）、finding（16列）、task（17列）、review_log（12列）、c_ai_org（12列）、c_ai_config（33列）当前基线列可读。未输出数据库凭据，未执行DDL/DML，无数据库迁移。
- 与测试包核对时，后端类、配置及其他非前端条目一致；业务页面在归一化资源引用哈希后一致。前端供应商包存在打包包装差异，两次本机构建也存在前端资源哈希差异，不将新包描述为与测试JAR逐字节相同。发布前后源码未变，后端内容与预检构建一致；实际交付资源按最终发布JAR重新核验。

## 发布验收与环境隔离

- 发布脚本退出0，正式readiness HTTP200/UP，外部管理端入口HTTP200。
- 外部入口及8个静态资源（含门诊质控、质控日志JS/CSS）HTTP200且逐字节匹配最终发布JAR。
- 未登录请求质控会话、病历列表、日志列表、日志选项4个接口均401，未放宽认证。
- 测试环境PID仍为93111，JAR、启动脚本、service.env摘要未变，readiness仍UP。
- 正式service.env摘要与启动脚本摘要保持不变，私有配置仍UID0/600；没有读取或输出配置正文。
- 技术发布与匿名鉴权检查已完成。本次未登录正式PHIS、未进行真实AI调用或医学审核，未回写PHIS。重启使原进程内BBP/tk会话失效，使用时需重新登录。

## 回滚留档

- JAR：`/data/floating-ball-server-production/floating-ball-server.jar.backup-20261207171342-64834`。
- 启动脚本：`/data/floating-ball-server-production/start.sh.backup-20261207171342-64834`。
- 旧日志：`/data/floating-ball-server-production/logs/archive/20261207171342-64834`。
- 本机证据前缀 `/tmp/xiaoshan-production-20261207-`，含 publish.log、before.txt、after.txt、verification.json、isolation.json、schema-check.log 和 source.patch。临时证据可能被清理，本记录保留关键结论及摘要。
