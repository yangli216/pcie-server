package com.regionalai.modelab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ModelAbTest {
    private static final String SSE = "text/event-stream; charset=utf-8";
    private static final String FULL = "{\"choices\":[{\"message\":{\"content\":\"完整回答\"},\"finish_reason\":\"stop\"}]}";
    private static final String FIRST = "data: {\"choices\":[{\"delta\":{\"content\":\"流式\"}}]}";
    private static final String NEXT = "data: {\"choices\":[{\"delta\":{\"content\":\"回答\"},\"finish_reason\":\"stop\"}]}";
    private static final GatewayForm FORM = new GatewayForm("test-ak", "test-sk", "test-tenant", "test-instance", false);

    @Test
    void matchesOfficialSignerAndSupportsBothTimestampFormats() throws Exception {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("request_body", "{\"content\":\"中文 + * ~ & 😀\"}");
        fields.put("access_key", "test-ak");
        fields.put("productInstanceId", "test-instance");
        fields.put("req_time", "2026-12-10T00:00:00Z");
        fields.put("sign_type", "HmacSHA1");
        // Golden result from AntchainUtils.getSignature in antchain-util:0.1.9.
        assertEquals("AKSdvNgNRMIBLWZMEKwjSC/nUBY=", GatewayForm.sign(fields, "test-sk"));
        Instant time = Instant.parse("2026-12-10T00:00:00.123Z");
        assertEquals("2026-12-10T00:00:00Z", decode(FORM.encode("中文", "req", time)).get("req_time"));
        GatewayForm epoch = new GatewayForm("a", "s", "c", "p", true);
        assertEquals(Long.toString(time.toEpochMilli()), decode(epoch.encode("中文", "req", time)).get("req_time"));
        GatewayForm withoutTenant = new GatewayForm("a", "s", "", "p", false);
        Map<String, String> withoutTenantFields = decode(withoutTenant.encode("中文", "req", time));
        assertFalse(withoutTenantFields.containsKey("custom_code"));
        String actual = withoutTenantFields.remove("sign");
        assertEquals(GatewayForm.sign(withoutTenantFields, "s"), actual);
    }

    @Test
    void sendsEquivalentRequestsAndReadsBothWireFormats() throws Exception {
        AtomicReference<JsonNode> left = new AtomicReference<>();
        AtomicReference<Map<String, String>> right = new AtomicReference<>();
        AtomicReference<String> bearer = new AtomicReference<>();
        AtomicReference<String> vendorBearer = new AtomicReference<>();
        try (Fixture baseline = new Fixture(exchange -> {
            left.set(ModelAb.JSON.readTree(exchange.getRequestBody()));
            bearer.set(exchange.getRequestHeaders().getFirst("Authorization"));
            if (left.get().path("stream").asBoolean()) {
                send(exchange, 200, SSE, ": ping\r\n\r\ndata: {\"choices\":[]}\r\n\r\n" + FIRST + "\r\n\r\n"
                    + NEXT + "\r\n\r\ndata: [DONE]\r\n\r\n");
            } else {
                send(exchange, 200, "application/json", FULL);
            }
        }); Fixture dt = new Fixture(exchange -> {
            vendorBearer.set(exchange.getRequestHeaders().getFirst("Authorization"));
            Map<String, String> fields = decode(read(exchange.getRequestBody()));
            right.set(fields);
            String id = fields.get("req_msg_id");
            JsonNode body = ModelAb.JSON.readTree(fields.get("request_body"));
            if (body.path("stream").asBoolean()) {
                send(exchange, 200, SSE, frame(id, "OK", FIRST) + frame(id, "OK", NEXT)
                    + frame(id, "OK", "data: {\"choices\":[],\"usage\":{\"completion_tokens\":2}}")
                    + frame(id, "OK", "data: [DONE]"));
            } else {
                send(exchange, 200, SSE, frame(id, "OK", FULL));
            }
        })) {
            for (boolean stream : new boolean[] {true, false}) {
                String expected = stream ? "流式回答" : "完整回答";
                assertEquals(expected, output(baseline.client(null), stream));
                assertEquals(expected, output(dt.client(FORM), stream));
                Map<String, String> fields = right.get();
                String sign = fields.remove("sign");
                assertEquals(GatewayForm.sign(fields, "test-sk"), sign);
                assertEquals("test-tenant", fields.get("custom_code"));
                assertEquals("test-instance", fields.get("productInstanceId"));
                assertFalse(fields.containsKey("product_instance_id"));
                assertEquals("antdigital.intellidoctor.llm.sse.query", fields.get("method"));
                assertEquals(fields.get("req_msg_id"), fields.get("trace_id"));
                assertFalse(fields.containsValue("test-sk"));
                assertNull(vendorBearer.get());
                assertEquals("Bearer baseline-key", bearer.get());
                ObjectNode vendor = (ObjectNode) ModelAb.JSON.readTree(fields.get("request_body"));
                assertEquals(ModelClient.DT_MODEL, vendor.remove("model").asText());
                assertEquals("baseline-test", ((ObjectNode) left.get()).remove("model").asText());
                assertTrue(vendor.path("enable_thinking").isBoolean());
                assertFalse(vendor.path("enable_thinking").booleanValue());
                assertEquals(left.get(), vendor);
            }
        }
    }

    @Test
    void preservesPartialOutputAndHidesRawErrors() throws Exception {
        try (Fixture dt = new Fixture(exchange -> {
            String id = decode(read(exchange.getRequestBody())).get("req_msg_id");
            String error = envelope(id, "API_UNAVAILABLE", "unexpected raw token").toString();
            String nested = ModelAb.JSON.createObjectNode().put("entity", error).toString();
            send(exchange, 200, SSE, frame(id, "OK", FIRST) + "data: " + nested + "\n\n");
        })) {
            StringBuilder partial = new StringBuilder();
            IOException error = assertThrows(ModelClient.ProtocolError.class,
                () -> dt.client(FORM).run(Sample.QA, true, UUID.randomUUID().toString(), partial::append));
            assertEquals("流式", partial.toString());
            assertTrue(error.getMessage().contains("API_UNAVAILABLE"));
            assertFalse(error.getMessage().contains("unexpected raw token"));
        }
    }

    @Test
    void rejectsMissingEndFrameAndInconsistentRequestId() throws Exception {
        try (Fixture unfinished = new Fixture(exchange -> send(exchange, 200, SSE, FIRST + "\n\n"));
             Fixture wrongId = new Fixture(exchange -> send(exchange, 200, SSE, frame("wrong-id", "OK", FULL)))) {
            assertTrue(assertThrows(ModelClient.ProtocolError.class,
                () -> output(unfinished.client(null), true)).getMessage().contains("[DONE]"));
            assertTrue(assertThrows(ModelClient.ProtocolError.class,
                () -> output(wrongId.client(FORM), false)).getMessage().contains("请求 ID 不匹配"));
        }
    }

    @Test
    void rejectsRedirectsWithoutForwardingCredentials() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        try (Fixture target = new Fixture(exchange -> {
            hits.incrementAndGet();
            send(exchange, 200, "application/json", FULL);
        }); Fixture redirect = new Fixture(exchange -> {
            exchange.getResponseHeaders().set("Location", target.url.toString());
            send(exchange, 307, "application/json", "{}");
        })) {
            assertTrue(assertThrows(ModelClient.ProtocolError.class,
                () -> output(redirect.client(null), false)).getMessage().contains("HTTP 307"));
            assertEquals(0, hits.get());
        }
    }

    @Test
    void verifiesStrictFixedJson() {
        assertEquals("", Sample.JSON.checkJson(Sample.JSON.demoOutput));
        assertFalse(Sample.JSON.checkJson(Sample.JSON.demoOutput + "{}").isEmpty());
        assertFalse(Sample.JSON.checkJson("输出：" + Sample.JSON.demoOutput).isEmpty());
        assertFalse(Sample.JSON.checkJson(Sample.JSON.demoOutput.replace("\"days\":3", "\"days\":\"3\"")).isEmpty());
        assertFalse(Sample.JSON.checkJson(Sample.JSON.demoOutput.replace("\"days\":3", "\"days\":3,\"days\":3")).isEmpty());
    }

    @Test
    void localPageApiReportsTimingsAndRejectsCrossOrigin() throws Exception {
        try (Fixture fixture = new Fixture(exchange -> send(exchange, 200, "application/json", FULL));
             ModelAb app = new ModelAb(0, fixture.client(null), fixture.client(null), false)) {
            String origin = app.start();
            String status = read(new URL(origin + "/api/status").openStream());
            assertTrue(status.contains("baseline-test"));
            assertFalse(status.contains("baseline-key"));
            String body = "{\"side\":\"baseline\",\"sample\":\"qa\",\"stream\":false}";
            String blocked = post(origin, "https://external.example", "/api/compare", body);
            assertTrue(blocked.split("\r\n", 2)[0].contains(" 403 "));
            String events = post(origin, origin, "/api/compare", body);
            assertTrue(events.split("\r\n", 2)[0].contains(" 200 "));
            assertTrue(events.contains("\"firstMs\":"));
            assertTrue(events.contains("\"totalMs\":"));
            assertTrue(events.contains("\"type\":\"done\""));
        }
    }

    @Test
    void gatewayPageAcceptsTransientCredentialsAndReportsTheActualRequestId() throws Exception {
        AtomicReference<String> wireId = new AtomicReference<>();
        AtomicReference<Map<String, String>> sent = new AtomicReference<>();
        try (Fixture fixture = new Fixture(exchange -> {
            Map<String, String> form = decode(read(exchange.getRequestBody()));
            sent.set(form);
            wireId.set(form.get("req_msg_id"));
            send(exchange, 200, SSE, frame(wireId.get(), "OK", FULL));
        }); ModelAb app = new ModelAb(0, null, null, false, fixture.url)) {
            String origin = app.start();
            assertTrue(read(new URL(origin).openStream()).contains("DTMedicus 服务验证"));
            assertFalse(read(new URL(origin + "/api/status").openStream()).contains("\"baseline\""));
            assertTrue(post(origin, origin, "/api/compare",
                "{\"side\":\"baseline\",\"sample\":\"qa\",\"stream\":false}").startsWith("HTTP/1.1 404"));
            String body = gatewayProbe().toString();
            assertTrue(post(origin, "https://external.example", "/api/dtmedicus", body).startsWith("HTTP/1.1 403"));
            assertTrue(post(origin, origin, "/api/dtmedicus", body.replace("input-sk", "")).startsWith("HTTP/1.1 400"));
            assertNull(sent.get());

            String events = post(origin, origin, "/api/dtmedicus", body);
            assertTrue(events.startsWith("HTTP/1.1 200"));
            assertTrue(events.toLowerCase(java.util.Locale.ROOT).contains("x-model-request-id: " + wireId.get()));
            assertTrue(wireId.get().matches("[0-9a-f]{32}"));
            assertTrue(events.contains("\"type\":\"done\""));
            assertFalse(events.contains("input-ak"));
            assertFalse(events.contains("input-sk"));
            assertEquals("input-ak", sent.get().get("access_key"));
            assertEquals("input-instance", sent.get().get("productInstanceId"));
            assertFalse(sent.get().containsKey("product_instance_id"));
            assertTrue(events.contains("\"productInstanceId\":\"input-instance\""));
            assertEquals("input-tenant", sent.get().get("custom_code"));
            assertEquals("confirmed.test.method", sent.get().get("method"));
            assertEquals("2.1", sent.get().get("version"));
            assertEquals("INPUT_PRODUCT", sent.get().get("_prod_code"));
            assertEquals("input-sdk", sent.get().get("base_sdk_version"));
            assertEquals("support-trace-id", sent.get().get("trace_id"));
            assertTrue(sent.get().get("req_time").matches("[0-9]{13}"));
            JsonNode modelRequest = ModelAb.JSON.readTree(sent.get().get("request_body"));
            assertEquals("input-model", modelRequest.path("model").textValue());
            assertEquals(512, modelRequest.path("max_tokens").intValue());
            assertEquals(0.9, modelRequest.path("top_p").doubleValue());
            assertFalse(modelRequest.has("temperature"));
            assertTrue(modelRequest.path("enable_thinking").booleanValue());
            assertTrue(events.contains("\"httpStatus\":200"));
            assertTrue(events.contains("\"resultCode\":\"OK\""));
            assertFalse(sent.get().containsValue("input-sk"));
            String sign = sent.get().remove("sign");
            assertEquals(GatewayForm.sign(sent.get(), "input-sk"), sign);
        }
    }

    @Test
    void includesGatewayFailureMetadataAndExcludesRawDiagnosticSecrets() throws Exception {
        try (Fixture fixture = new Fixture(exchange -> {
            Map<String, String> form = decode(read(exchange.getRequestBody()));
            ObjectNode error = envelope(form.get("req_msg_id"), "API_UNAVAILABLE", "");
            ((ObjectNode) error.path("response")).put("result_msg", "raw-result-msg with input-sk");
            ObjectNode nested = ModelAb.JSON.createObjectNode().put("entity", error.toString());
            send(exchange, 200, SSE, "data: " + nested + "\n\n");
        }); ModelAb app = new ModelAb(0, null, null, false, fixture.url)) {
            String origin = app.start();
            ObjectNode request = gatewayProbe();
            ((ObjectNode) request.path("gateway")).put("trace_id", "input-ak");
            String events = post(origin, origin, "/api/dtmedicus", request.toString());
            assertTrue(events.contains("\"type\":\"error\""));
            assertTrue(events.contains("\"httpStatus\":200"));
            assertTrue(events.contains("\"resultCode\":\"API_UNAVAILABLE\""));
            assertTrue(events.contains("\"trace_id\":\"[已隐藏]\""));
            assertFalse(events.contains("raw-result-msg"));
            assertFalse(events.contains("input-ak"));
            assertFalse(events.contains("input-sk"));
            assertFalse(events.contains("\"messages\""));
            assertFalse(events.contains("\"access_key\""));
            assertFalse(events.contains("\"sign\""));
        }
    }

    @Test
    void servesBothTransportModesWithGatewayRestrictedContentPolicy() throws Exception {
        try (ModelAb app = new ModelAb(0, null, null, false)) {
            URL url = new URL(app.start() + "/dtmedicus-direct");
            java.net.URLConnection connection = url.openConnection();
            String page = read(connection.getInputStream());
            assertTrue(connection.getHeaderField("Content-Security-Policy")
                .contains("connect-src 'self' https://stream-openapi.antdigital.com;"));
            assertTrue(page.contains("fetch(GATEWAY"));
            assertTrue(page.contains("fetch('/api/dtmedicus'"));
            assertTrue(page.contains("name=\"productInstanceId\""));
            assertTrue(page.contains("id=\"transport\""));
            assertEquals(page, read(new URL(url, "/").openStream()));
        }
    }

    private static ObjectNode gatewayProbe() {
        ObjectNode request = ModelAb.JSON.createObjectNode().put("sample", "qa").put("stream", false);
        request.putObject("gateway")
            .put("ak", "input-ak").put("sk", "input-sk").put("productInstanceId", "input-instance")
            .put("custom_code", "input-tenant").put("method", "confirmed.test.method").put("version", "2.1")
            .put("_prod_code", "INPUT_PRODUCT").put("base_sdk_version", "input-sdk")
            .put("trace_id", "support-trace-id").put("timeFormat", "epoch-ms");
        request.putObject("options").put("model", "input-model").put("max_tokens", 512)
            .put("top_p", 0.9).putNull("temperature").put("enable_thinking", true)
            .put("connectSeconds", 3).put("readSeconds", 25);
        request.set("messages", Sample.QA.messages());
        return request;
    }

    private static String post(String origin, String headerOrigin, String path, String body) throws IOException {
        URL address = new URL(origin);
        String request = "POST " + path + " HTTP/1.0\r\nHost: " + address.getAuthority()
            + "\r\nOrigin: " + headerOrigin + "\r\nContent-Type: application/json\r\nX-Model-AB: 1"
            + "\r\nContent-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + body;
        try (Socket socket = new Socket(address.getHost(), address.getPort())) {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            return read(socket.getInputStream());
        }
    }

    private static String output(ModelClient client, boolean stream) throws IOException {
        StringBuilder text = new StringBuilder();
        assertEquals("stop", client.run(Sample.LONG, stream, UUID.randomUUID().toString(), text::append));
        return text.toString();
    }

    private static String frame(String id, String code, String message) {
        return "data: " + envelope(id, code, message) + "\n\n";
    }

    private static ObjectNode envelope(String id, String code, String message) {
        ObjectNode envelope = ModelAb.JSON.createObjectNode();
        envelope.putObject("response").put("req_msg_id", id).put("result_code", code).put("message", message);
        return envelope;
    }

    private static Map<String, String> decode(String form) throws IOException {
        Map<String, String> decoded = new LinkedHashMap<>();
        for (String param : form.split("&")) {
            String[] pair = param.split("=", 2);
            decoded.put(URLDecoder.decode(pair[0], "UTF-8"), URLDecoder.decode(pair[1], "UTF-8"));
        }
        return decoded;
    }

    private static String read(InputStream input) throws IOException {
        try (InputStream in = input; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) bytes.write(buffer, 0, count);
            return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void send(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class Fixture implements AutoCloseable {
        private final HttpServer server;
        private final URL url;

        Fixture(Handler handler) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            url = new URL("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            server.createContext("/", exchange -> {
                try {
                    handler.handle(exchange);
                } finally {
                    exchange.close();
                }
            });
            server.start();
        }

        ModelClient client(GatewayForm gateway) {
            return new ModelClient(url, gateway == null ? "baseline-test" : ModelClient.DT_MODEL, "baseline-key", gateway, false);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
