# 本地模型 A/B 验证

左侧为现用 OpenAI 兼容模型，右侧为 DTMedicus-LLM。两侧共用问答、长文本和固定 JSON 三组非临床合成输入，以及相同的 temperature、max_tokens 和流式开关。

## 单独验证 DTMedicus

本机启动后，在 [DTMedicus 验证页](http://127.0.0.1:8789/) 切换「本机代理」和「浏览器直连」。两条链路使用同一份凭据和请求表单，切换时保留输入。页面并排保留两条链路各自的最近一次请求摘要。直接打开 HTML 文件时使用浏览器直连。

### 浏览器直连

直接在浏览器打开 [dtmedicus-direct.html](src/main/resources/web/dtmedicus-direct.html)，或访问已启动工具的 [直连页](http://127.0.0.1:8789/dtmedicus-direct)。页面使用 Web Crypto 签名，直接 POST 到蚂蚁数科生产网关。使用驼峰 `productInstanceId`，请求 ID 默认按供应商 SDK 生成 32 位无连字符值。工具不会持久化凭据。

本地文件和环回页面的浏览器来源不同，网关须允许对应的跨域来源方可读取结果。若浏览器拦截响应，可在页面切回本机代理对照，并在开发者工具中检查是否为 CORS。

### 本机代理

在仓库根目录构建并启动，独立模式只绑定本机环回端口。第二条命令可在 `--dtmedicus` 后加端口号，默认 8789。

```sh
mvn -f tools/model-ab/pom.xml package
java -jar tools/model-ab/target/model-ab.jar --dtmedicus
```

打开 [DTMedicus 验证页](http://127.0.0.1:8789)。在页面填写 AK、SK，确认路由参数、时间戳格式和租户编码。可调整模型、采样参数、消息和连接/读取超时。网关 HTTPS 地址、请求方式和 `HmacSHA1` 签名类型采用供应商文档定义，页面展示实际值。请求 ID 和时间戳由后端生成。独立启动无需配置文件或现用模型地址。

现场确认产品实例参数使用驼峰 `productInstanceId`。单页和 A/B 模式都使用该字段进行签名和发送，配置项为 `dtmedicus.productInstanceId`。

页面以同源 POST 把凭据交给本机后端签名。工具不持久化输入的凭据。运行后可复制联调信息给供应商，包括本次签名使用的公开参数、模型参数、请求 ID、HTTP 状态和网关业务码。复制内容仅通过白名单生成，排除凭据、签名和消息正文。工具以 `--demo` 启动时也可打开 `/dtmedicus`，该模式使用模拟回答。

## 启动

在仓库根目录执行以下命令，使用 Java 8 或更新版本和 Maven。

```sh
mvn -f tools/model-ab/pom.xml package
java -jar tools/model-ab/target/model-ab.jar --demo
```

打开 [http://127.0.0.1:8787](http://127.0.0.1:8787)。演示模式用固定模拟回答，可操作整个页面，无需凭据或联网。

真实联调使用模板中的环回端口 8788，可以与 8787 的演示并存。先准备私有配置。

```sh
mkdir -p tools/model-ab/.local
chmod 700 tools/model-ab/.local
(umask 077; cp -n tools/model-ab/config.example.properties tools/model-ab/.local/config.properties)
chmod 600 tools/model-ab/.local/config.properties
```

填写 `tools/model-ab/.local/config.properties` 内的现用模型 HTTPS 完整地址（含 `/chat/completions`）、模型名、Bearer Key，以及供应商开通的 AK、SK 和产品实例 ID。已拿到租户编码时填写 `dtmedicus.customCode`。该项留空时请求省略 `custom_code`，可用于网关联调，实际调用以供应商的租户开通配置为准。页面无需输入凭据。

```sh
java -jar tools/model-ab/target/model-ab.jar tools/model-ab/.local/config.properties
```

打开 [http://127.0.0.1:8788](http://127.0.0.1:8788)，或访问配置中 `port` 指定的环回端口。工具直接比较两套上游，独立于 PCIE Server 应用、设备鉴权、数据库和门诊质控。页面只发送固定样例编号和模式。DTMedicus 地址固定为供应商文档中的 HTTPS 网关，请求禁止自动重定向。应使用已授权的测试租户，模型调用可能计费。

## 如何看结果

- 流式首字为本地后端收到首个非空正文增量的时间。非流式显示收到完整回答的首包耗时。总耗时是从后端开始请求到结果完成或失败，包含签名和网络耗时。
- 可选的 `comparison.enableThinking=true|false` 会向两侧发送相同的 `enable_thinking` 参数。留空时使用各供应商默认值。与 PCIE 的当前 DashScope 配置对比时，可设为与部署相同的值。
- 流式请求遇到网关错误、缺失结束帧或输出上限会显示错误，并保留已收到的正文。固定 JSON 样例校验能否直接解析，以及字段、类型和预置值是否匹配。
- 网关公共参数表将 `req_time` 写为毫秒，Java 示例所用 `antchain-util:0.1.9` 实际输出 UTC 秒精度字符串。默认跟随 SDK 示例，可按供应商确认结果将 `dtmedicus.timestamp` 改为 `epoch-ms`。请求签名用同版本 SDK 的测试向量验证。响应检查 HTTPS、信封结构和有返回时的请求 ID。DTMedicus 专用响应验签规则仍需供应商确认。
- 单测内置模拟网关，覆盖请求签名、表单编码、两种回包及错误处理。演示和模拟网关结果用于本地验证，供应商连通性和真实模型输出以填写凭据后的结果为准。
