package com.regionalai.modelab;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.net.ssl.SSLException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class ModelAb implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final String DT_URL = "https://stream-openapi.antdigital.com/gateway-stream.do";
    private static final int DEFAULT_PORT = 8787;
    private static final int DTMEDICUS_PORT = 8789;
    private static final int MAX_OUTPUT_LENGTH = 256 * 1024;

    private final HttpServer server;
    private final ExecutorService workers;
    private final Semaphore calls = new Semaphore(4);
    private final ModelClient baseline;
    private final ModelClient dtmedicus;
    private final URL gatewayEndpoint;
    private final boolean demo;
    private final String authority;

    ModelAb(int port, ModelClient baseline, ModelClient dtmedicus, boolean demo) throws IOException {
        this(port, baseline, dtmedicus, demo, new URL(DT_URL));
    }

    ModelAb(int port, ModelClient baseline, ModelClient dtmedicus, boolean demo, URL gatewayEndpoint) throws IOException {
        this.baseline = baseline;
        this.dtmedicus = dtmedicus;
        this.demo = demo;
        this.gatewayEndpoint = gatewayEndpoint;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
        authority = "127.0.0.1:" + server.getAddress().getPort();
        workers = new ThreadPoolExecutor(6, 6, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(12));
        server.setExecutor(workers);
        server.createContext("/", this::serve);
    }

    public static void main(String[] args) throws IOException {
        ModelAb app;
        try {
            if (args.length >= 1 && args.length <= 2 && "--dtmedicus".equals(args[0])) {
                app = new ModelAb(args.length == 2 ? parsePort(args[1]) : DTMEDICUS_PORT, null, null, false);
            } else if (args.length >= 1 && args.length <= 2 && "--demo".equals(args[0])) {
                int port = args.length == 2 ? parsePort(args[1]) : DEFAULT_PORT;
                app = new ModelAb(port, demoClient("现用模型（模拟）", 32), demoClient(ModelClient.DT_MODEL, 48), true);
            } else if (args.length == 1 && !args[0].startsWith("--")) {
                app = fromProperties(args[0]);
            } else {
                throw new IllegalArgumentException("用法  java -jar model-ab.jar --dtmedicus [端口] | --demo [端口] | <私有配置文件>");
            }
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(2);
            return;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(app::close));
        String name = app.baseline == null ? "DTMedicus 验证工具" : "模型 A/B 验证工具";
        System.out.println(name + "  " + app.start() + (app.demo ? "  [演示模式]" : ""));
    }

    String start() {
        server.start();
        return "http://" + authority;
    }

    private static ModelAb fromProperties(String path) throws IOException {
        Properties settings = new Properties();
        try (java.io.Reader input = Files.newBufferedReader(Paths.get(path), StandardCharsets.UTF_8)) {
            settings.load(input);
        }
        String timeFormat = settings.getProperty("dtmedicus.timestamp", "sdk-utc").trim();
        if (!"sdk-utc".equals(timeFormat) && !"epoch-ms".equals(timeFormat)) {
            throw new IllegalArgumentException("dtmedicus.timestamp 必须为 sdk-utc 或 epoch-ms");
        }
        URL baselineUrl = baselineEndpoint(required(settings, "baseline.url"));
        String thinking = settings.getProperty("comparison.enableThinking", "").trim();
        if (!thinking.isEmpty() && !"true".equals(thinking) && !"false".equals(thinking)) {
            throw new IllegalArgumentException("comparison.enableThinking 必须为 true、false 或留空");
        }
        Boolean enableThinking = thinking.isEmpty() ? null : Boolean.valueOf(thinking);
        ModelClient baseline = new ModelClient(baselineUrl, required(settings, "baseline.model"),
            settings.getProperty("baseline.apiKey", "").trim(), null, enableThinking);
        GatewayForm form = new GatewayForm(required(settings, "dtmedicus.ak"), required(settings, "dtmedicus.sk"),
            settings.getProperty("dtmedicus.customCode", "").trim(), required(settings, "dtmedicus.productInstanceId"),
            "epoch-ms".equals(timeFormat));
        ModelClient dtmedicus = new ModelClient(new URL(DT_URL), ModelClient.DT_MODEL, "", form, enableThinking);
        int port = parsePort(settings.getProperty("port", String.valueOf(DEFAULT_PORT)).trim());
        return new ModelAb(port, baseline, dtmedicus, false);
    }

    private static int parsePort(String text) {
        int port;
        try {
            port = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("port 必须为 1 至 65535 的整数");
        }
        if (port < 1 || port > 65535) throw new IllegalArgumentException("port 必须为 1 至 65535 的整数");
        return port;
    }

    private static URL baselineEndpoint(String text) {
        try {
            URI uri = new URI(text);
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                && uri.getQuery() == null && uri.getFragment() == null && uri.getPath().endsWith("/chat/completions")) {
                return uri.toURL();
            }
        } catch (java.net.URISyntaxException | IOException ignored) {
            // Avoid emitting a configuration value that might contain credentials.
        }
        throw new IllegalArgumentException("baseline.url 必须是以 /chat/completions 结尾的 HTTPS 地址");
    }

    private static String required(Properties settings, String name) {
        String value = settings.getProperty(name, "").trim();
        if (value.isEmpty()) throw new IllegalArgumentException("缺少后端配置 " + name);
        return value;
    }

    private void serve(HttpExchange exchange) throws IOException {
        try {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'");
            if (!authority.equals(exchange.getRequestHeaders().getFirst("Host"))) {
                reject(exchange, 403, "请从工具的环回地址访问");
                return;
            }
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if ("GET".equals(method)) {
                switch (path) {
                    case "/":
                        if (baseline == null) gatewayPage(exchange);
                        else asset(exchange, "index.html", "text/html");
                        return;
                    case "/dtmedicus":
                    case "/dtmedicus-direct":
                        gatewayPage(exchange);
                        return;
                    case "/app.css": asset(exchange, "app.css", "text/css"); return;
                    case "/app.js": asset(exchange, "app.js", "text/javascript"); return;
                    case "/api/status": status(exchange); return;
                    default: break;
                }
            }
            if ("POST".equals(method)) {
                if ("/api/compare".equals(path) && baseline != null) {
                    runRequest(exchange, false);
                    return;
                }
                if ("/api/dtmedicus".equals(path)) {
                    runRequest(exchange, true);
                    return;
                }
            }
            reject(exchange, 404, "未知请求");
        } finally {
            exchange.close();
        }
    }

    private void status(HttpExchange exchange) throws IOException {
        ObjectNode info = JSON.createObjectNode();
        info.put("demo", demo).put("temperature", Sample.TEMPERATURE).put("maxTokens", Sample.MAX_TOKENS);
        if (baseline != null) {
            if (baseline.enableThinking != null) info.put("enableThinking", baseline.enableThinking);
            info.put("baseline", baseline.model);
        }
        info.put("dtmedicus", ModelClient.DT_MODEL);
        ArrayNode samples = info.putArray("samples");
        for (Sample sample : Sample.values()) {
            samples.addObject().put("id", sample.id).put("label", sample.label).set("messages", sample.messages());
        }
        send(exchange, 200, "application/json", JSON.writeValueAsBytes(info));
    }

    private void runRequest(HttpExchange exchange, boolean manualGateway) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (!("http://" + authority).equals(exchange.getRequestHeaders().getFirst("Origin"))
            || !"1".equals(exchange.getRequestHeaders().getFirst("X-Model-AB"))) {
            reject(exchange, 403, "只接受本地页面发起的请求");
            return;
        }
        if (contentType == null || !"application/json".equalsIgnoreCase(contentType.split(";", 2)[0].trim())) {
            reject(exchange, 415, "请求必须为 JSON");
            return;
        }
        JsonNode request;
        try {
            request = JSON.readTree(new ModelClient.LimitedInput(exchange.getRequestBody(), manualGateway ? 32 * 1024 : 4096));
        } catch (JsonProcessingException | ModelClient.ProtocolError e) {
            reject(exchange, 400, "请求 JSON 无效或过大");
            return;
        }
        if (request == null || !request.isObject() || request.size() != (manualGateway ? 5 : 3)
            || !request.path("stream").isBoolean()) {
            reject(exchange, 400, "请求字段不完整或格式无效");
            return;
        }
        Sample sample = Sample.find(request.path("sample").asText());
        if (sample == null) {
            reject(exchange, 400, "请选择有效的测试样例");
            return;
        }
        String requestId = UUID.randomUUID().toString();
        final String upstreamRequestId = manualGateway ? requestId.replace("-", "") : requestId;
        ModelCall call;
        Sample jsonCheckSample = sample;
        ObjectNode diagnostics = null;
        boolean gatewayRequest = manualGateway || "dtmedicus".equals(request.path("side").asText());
        if (manualGateway) {
            try {
                GatewayProbe probe = new GatewayProbe(request, sample);
                call = sink -> probe.run(gatewayEndpoint, demo ? dtmedicus : null, upstreamRequestId, sink);
                jsonCheckSample = probe.jsonCheckSample();
                diagnostics = probe.diagnostics;
            } catch (IllegalArgumentException e) {
                reject(exchange, 400, e.getMessage());
                return;
            }
        } else {
            ModelClient client = gatewayRequest ? dtmedicus : "baseline".equals(request.path("side").asText()) ? baseline : null;
            if (client == null) {
                reject(exchange, 400, "请选择有效的模型");
                return;
            }
            call = sink -> client.run(sample, request.path("stream").booleanValue(), requestId, sink);
        }
        if (!calls.tryAcquire()) {
            reject(exchange, 429, "本地并发已满，请稍后再试");
            return;
        }
        try {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
            if (gatewayRequest) exchange.getResponseHeaders().set("X-Model-Request-Id", upstreamRequestId);
            exchange.sendResponseHeaders(200, 0);
            OutputStream output = exchange.getResponseBody();
            new Run(output, jsonCheckSample, diagnostics).execute(call);
        } finally {
            calls.release();
        }
    }

    private static void gatewayPage(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Security-Policy",
            "default-src 'none'; connect-src 'self' https://stream-openapi.antdigital.com; "
                + "script-src 'unsafe-inline'; style-src 'unsafe-inline'; base-uri 'none'; "
                + "form-action 'none'; frame-ancestors 'none'");
        asset(exchange, "dtmedicus-direct.html", "text/html");
    }

    private static void asset(HttpExchange exchange, String name, String type) throws IOException {
        try (InputStream input = ModelAb.class.getResourceAsStream("/web/" + name)) {
            if (input == null) throw new IOException("缺少页面资源 " + name);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            send(exchange, 200, type, bytes.toByteArray());
        }
    }

    private static void reject(HttpExchange exchange, int status, String message) throws IOException {
        send(exchange, status, "application/json", JSON.writeValueAsBytes(JSON.createObjectNode().put("error", message)));
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] bytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static ModelClient demoClient(String name, int delay) {
        return new ModelClient(null, name, "", null) {
            @Override
            String run(Sample sample, boolean stream, String requestId, TextSink sink) throws IOException {
                String text = sample.demoOutput;
                pause(delay * 4);
                if (!stream) {
                    pause(delay * 5);
                    sink.accept(text);
                    return "stop";
                }
                int chunkSize = Math.max(8, text.length() / 22);
                for (int start = 0; start < text.length(); start += chunkSize) {
                    sink.accept(text.substring(start, Math.min(start + chunkSize, text.length())));
                    pause(delay);
                }
                return "stop";
            }
        };
    }

    private static void pause(int millis) throws IOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("模拟调用中断");
        }
    }

    @Override
    public void close() {
        server.stop(0);
        workers.shutdownNow();
    }

    @FunctionalInterface
    private interface ModelCall {
        String run(ModelClient.TextSink sink) throws IOException;
    }

    private static final class Run {
        private final long start = System.nanoTime();
        private final OutputStream output;
        private final Sample sample;
        private final ObjectNode diagnostics;
        private final StringBuilder answer = new StringBuilder();
        private Long firstMs;

        Run(OutputStream output, Sample sample, ObjectNode diagnostics) {
            this.output = output;
            this.sample = sample;
            this.diagnostics = diagnostics;
        }

        void execute(ModelCall call) throws IOException {
            String finish;
            try {
                finish = call.run(this::accept);
                if ("length".equals(finish)) throw new ModelClient.ProtocolError("达到模型输出长度上限，回答可能被截断");
                if ("content_filter".equals(finish)) throw new ModelClient.ProtocolError("模型因内容过滤停止");
                if (!finish.isEmpty() && !"stop".equals(finish)) throw new ModelClient.ProtocolError("模型未按正文输出协议正常结束");
                if (firstMs == null) throw new ModelClient.ProtocolError("模型未返回可显示的正文");
            } catch (ModelClient.ProtocolError e) {
                error(e.getMessage());
                return;
            } catch (SocketTimeoutException e) {
                error("上游连接或读取超时");
                return;
            } catch (SSLException e) {
                error("上游 HTTPS 握手失败");
                return;
            } catch (JsonProcessingException e) {
                error("上游 JSON 格式无效");
                return;
            } catch (IOException e) {
                error("上游网络连接失败或流中断");
                return;
            }
            ObjectNode event = summary("done");
            if (sample == Sample.JSON) {
                String issue = sample.checkJson(answer.toString());
                event.put("jsonOk", issue.isEmpty()).put("jsonIssue", issue);
            }
            write(event);
        }

        private void accept(String text) throws IOException {
            if (text.isEmpty()) return;
            if (answer.length() + text.length() > MAX_OUTPUT_LENGTH) {
                throw new ModelClient.ProtocolError("回答超过本地展示上限");
            }
            if (firstMs == null && !text.trim().isEmpty()) firstMs = elapsed();
            answer.append(text);
            ObjectNode event = JSON.createObjectNode().put("type", "delta").put("text", text);
            if (firstMs != null) event.put("firstMs", firstMs);
            write(event);
        }

        private long elapsed() {
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }

        private ObjectNode summary(String type) {
            ObjectNode event = JSON.createObjectNode().put("type", type).put("totalMs", elapsed());
            if (firstMs != null) event.put("firstMs", firstMs);
            if (diagnostics != null) event.set("diagnostics", diagnostics);
            return event;
        }

        private void error(String message) throws IOException {
            write(summary("error").put("error", message));
        }

        private void write(ObjectNode event) throws IOException {
            output.write(("data: " + JSON.writeValueAsString(event) + "\n\n").getBytes(StandardCharsets.UTF_8));
            output.flush();
        }
    }
}
