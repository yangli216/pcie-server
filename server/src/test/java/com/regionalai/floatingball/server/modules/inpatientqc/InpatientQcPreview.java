package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.security.AdminContextHolder;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Test classpath only. No application context, credentials, JDBC, HIS, or upstream AI. */
public final class InpatientQcPreview {
    private final InpatientQcFixture fixture;
    private final CombinedQcFixture combined;
    private final MockMvc mvc;
    private final String token = UUID.randomUUID().toString();

    private InpatientQcPreview(boolean wire) throws IOException {
        combined = new CombinedQcFixture(wire);
        fixture = combined.inpatient;
        mvc = combined.mvc;
    }

    public static void main(String[] args) throws Exception {
        ((ch.qos.logback.classic.Logger) LoggerFactory.getLogger("ROOT")).setLevel(ch.qos.logback.classic.Level.WARN);
        InpatientQcPreview preview = new InpatientQcPreview(args.length == 1 && "--loopback".equals(args[0]));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", preview::handle);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(0);
            preview.combined.close();
        }));
        server.start();
        System.out.println("http://127.0.0.1:" + server.getAddress().getPort() + "/admin/#/inpatient-qc");
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        try {
            if (!("127.0.0.1:" + exchange.getLocalAddress().getPort()).equals(exchange.getRequestHeaders().getFirst("Host"))) {
                exchange.sendResponseHeaders(403, -1);
            } else if ((path.startsWith("/admin/api/emr-qc/") || path.equals("/admin/api/emr-qc-logs")
                || path.startsWith("/admin/api/emr-qc-logs/")) &&
                ("Bearer " + token).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                AdminContextHolder.set(fixture.user);
                MockHttpServletResponse response = mvc.perform(MockMvcRequestBuilders.request(
                        HttpMethod.valueOf(exchange.getRequestMethod()), exchange.getRequestURI())
                    .contentType("application/json").content(StreamUtils.copyToByteArray(exchange.getRequestBody())))
                    .andReturn().getResponse();
                send(exchange, response.getStatus(), response.getContentType(), response.getContentAsByteArray());
            } else if ("/admin/".equals(path)) {
                String bootstrap = "<link rel=icon href=data:,><script>localStorage.setItem('floating-ball-admin-token','" + token
                    + "');localStorage.setItem('floating-ball-admin-user',JSON.stringify("
                    + fixture.json.writeValueAsString(fixture.user) + "));</script>";
                String index = new String(asset("/admin/index.html"), StandardCharsets.UTF_8)
                    .replace("</head>", bootstrap + "</head>");
                send(exchange, 200, "text/html;charset=UTF-8", index.getBytes(StandardCharsets.UTF_8));
            } else if (path.matches("/admin/assets/[A-Za-z0-9_\\-]+\\.(js|css|woff|ttf|woff2)")) {
                String mime = path.endsWith(".js") ? "text/javascript" : path.endsWith(".css") ? "text/css" : "application/octet-stream";
                send(exchange, 200, mime, asset(path));
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
        } catch (Exception error) {
            exchange.sendResponseHeaders(500, -1);
        } finally {
            AdminContextHolder.clear();
            exchange.close();
        }
    }

    private byte[] asset(String path) throws IOException {
        try (InputStream in = new ClassPathResource("static" + path).getInputStream()) {
            return StreamUtils.copyToByteArray(in);
        }
    }

    private void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }
}
