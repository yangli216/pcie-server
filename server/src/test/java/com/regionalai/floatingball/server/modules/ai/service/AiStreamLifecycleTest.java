package com.regionalai.floatingball.server.modules.ai.service;

import com.regionalai.floatingball.server.common.outbound.CancellableStreamingRequestFactory;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityProperties;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.modules.ai.dto.ChatRequest;
import com.regionalai.floatingball.server.modules.audit.service.AuditService;
import com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig;
import com.regionalai.floatingball.server.modules.config.service.ConfigService;
import com.regionalai.floatingball.server.modules.device.entity.AiDevice;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.http.impl.client.HttpClients;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiStreamLifecycleTest {
    @Test
    void protocolCompletionOrFailureDoesNotWaitForProviderEof() throws Exception {
        for (boolean valid : new boolean[] { true, false }) {
            try (ServerSocket server = new ServerSocket(0)) {
                ExecutorService threads = Executors.newFixedThreadPool(2);
                CancellableStreamingRequestFactory factory = new CancellableStreamingRequestFactory(HttpClients.custom().disableAutomaticRetries().build());
                factory.setReadTimeout(30000);
                try {
                    Future<Integer> peer = threads.submit(() -> {
                        try (Socket socket = server.accept()) {
                            socket.setSoTimeout(3000);
                            BufferedReader request = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                            String line; int length = 0;
                            while ((line = request.readLine()) != null && !line.isEmpty()) {
                                if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
                            }
                            for (int i = 0; i < length; i++) request.read();
                            String frames = valid ? "data: {\"choices\":[{\"delta\":{\"content\":\"synthetic\"}}]}\n\ndata: [DONE]\n\n" : "data: {bad-json}\n\n";
                            String response = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n"
                                + Integer.toHexString(frames.length()) + "\r\n" + frames + "\r\n";
                            socket.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8)); socket.getOutputStream().flush();
                            try { return socket.getInputStream().read(); } catch (SocketException closed) { return -1; }
                        }
                    });
                    ConfigService configs = mock(ConfigService.class); AuditService audit = mock(AuditService.class);
                    ResolvedAiConfig config = new ResolvedAiConfig(); config.setBaseUrl("http://127.0.0.1:" + server.getLocalPort());
                    config.setModel("synthetic"); config.setApiKey("synthetic"); when(configs.resolveByDevice(any())).thenReturn(config);
                    RestTemplate rest = new RestTemplate(factory);
                    AiProxyService service = new AiProxyService(configs, audit, rest, new ObjectMapper(),
                        new OutboundSecurityService(new OutboundSecurityProperties()), Runnable::run, rest);
                    ChatRequest request = new ChatRequest(); request.setStream(true);
                    java.util.Map<String, Object> message = new java.util.HashMap<String, Object>();
                    message.put("role", "user"); message.put("content", "synthetic"); request.setMessages(java.util.Collections.singletonList(message));
                    threads.submit(() -> service.chatStream(new AiDevice(), request)).get(2, TimeUnit.SECONDS);
                    assertThat(peer.get(2, TimeUnit.SECONDS)).isEqualTo(-1);
                    verify(audit).saveSystemLog(any(), anyString(), anyString(), anyString(), any(), eq(valid));
                } finally { factory.destroy(); threads.shutdownNow(); }
            }
        }
    }

    @Test
    void cancellationClosesRealSocketDuringHeadersAndBodyWait() throws Exception {
        for (boolean sendHeaders : new boolean[] { false, true }) {
            try (ServerSocket server = new ServerSocket(0)) {
                ExecutorService threads = Executors.newFixedThreadPool(2);
                CancellableStreamingRequestFactory factory = new CancellableStreamingRequestFactory(HttpClients.custom().disableAutomaticRetries().build());
                factory.setReadTimeout(30000);
                CountDownLatch ready = new CountDownLatch(1);
                CountDownLatch readingBody = new CountDownLatch(1);
                try {
                    Future<Integer> peer = threads.submit(() -> {
                        try (Socket socket = server.accept()) {
                            socket.setSoTimeout(3000);
                            BufferedReader request = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                            String line;
                            while ((line = request.readLine()) != null && !line.isEmpty()) { }
                            if (sendHeaders) {
                                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n1\r\nx\r\n".getBytes(StandardCharsets.UTF_8));
                                socket.getOutputStream().flush();
                            }
                            ready.countDown();
                            try { return socket.getInputStream().read(); } catch (SocketException closed) { return -1; }
                        }
                    });
                    CancellableStreamingRequestFactory.Cancellation cancellation = new CancellableStreamingRequestFactory.Cancellation();
                    Future<?> worker = threads.submit(() -> {
                        try (AutoCloseable binding = CancellableStreamingRequestFactory.bind(cancellation)) {
                            new RestTemplate(factory).execute("http://127.0.0.1:" + server.getLocalPort(), HttpMethod.GET, null,
                                response -> { response.getBody().read(); readingBody.countDown(); while (response.getBody().read() >= 0) { } return null; });
                        } catch (Exception expected) { /* An aborted real request must leave the read loop. */ }
                    });
                    assertThat(ready.await(2, TimeUnit.SECONDS)).isTrue();
                    if (sendHeaders) assertThat(readingBody.await(2, TimeUnit.SECONDS)).isTrue();
                    cancellation.cancel();
                    worker.get(2, TimeUnit.SECONDS);
                    assertThat(peer.get(2, TimeUnit.SECONDS)).isEqualTo(-1);
                } finally { factory.destroy(); threads.shutdownNow(); }
            }
        }
    }

    @Test
    void queuedCancellationRemovesWorkAndAuditsOnlyOnce() throws Exception {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(2));
        CountDownLatch hold = new CountDownLatch(1);
        try {
            executor.execute(() -> { try { hold.await(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } });
            AtomicInteger modelCalls = new AtomicInteger(); AtomicInteger audits = new AtomicInteger();
            AiStreamLifecycle lifecycle = new AiStreamLifecycle(new SseEmitter(), executor, kind -> audits.incrementAndGet());
            lifecycle.submit(modelCalls::incrementAndGet);
            assertThat(executor.getQueue()).hasSize(1);
            lifecycle.cancel("timeout"); lifecycle.cancel("downstream");
            assertThat(executor.getQueue()).isEmpty();
            hold.countDown(); executor.shutdown();
            assertThat(executor.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
            assertThat(modelCalls.get()).isZero(); assertThat(audits.get()).isEqualTo(1);
        } finally { hold.countDown(); executor.shutdownNow(); }
    }

    @Test
    void downstreamSendFailureHasItsOwnTerminalClassification() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        doThrow(new IOException("synthetic socket timeout")).when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        java.util.List<String> kinds = new java.util.ArrayList<String>();
        AiStreamLifecycle lifecycle = new AiStreamLifecycle(emitter, Runnable::run, kinds::add);
        assertThatThrownBy(() -> lifecycle.send("synthetic")).isInstanceOf(AiStreamLifecycle.Stopped.class);
        assertThat(lifecycle.claimTerminal()).isFalse();
        lifecycle.cancel("timeout");
        assertThat(kinds).containsExactly("downstream");
    }
}
