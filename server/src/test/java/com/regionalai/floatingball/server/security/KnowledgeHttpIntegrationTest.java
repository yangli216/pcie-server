package com.regionalai.floatingball.server.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.modules.device.entity.AiDevice;
import com.regionalai.floatingball.server.modules.device.service.DeviceService;
import com.regionalai.floatingball.server.modules.release.service.ReleaseService;
import com.regionalai.floatingball.server.modules.security.service.SecurityRejectionLogService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.reactive.function.client.WebClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "server.address=127.0.0.1", "FB_DB_URL=jdbc:oracle:thin:@//synthetic.invalid:1521/test",
    "FB_DB_USERNAME=synthetic", "FB_DB_PASSWORD=synthetic", "FB_AES_KEY=synthetic-key-17",
    "floating-ball.feature-event.schema-validation.enabled=false"
})
class KnowledgeHttpIntegrationTest {
    @MockitoBean DataSource dataSource;
    @MockitoBean DeviceService deviceService;
    @MockitoBean ReleaseService releases;
    @MockitoBean SecurityRejectionLogService rejections;
    @Autowired ObjectMapper mapper;
    @Autowired WebClient webClient;
    @Value("${local.server.port}") int port;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    void productionWebClientDecodesJackson2ResponsesFromTheEmbeddedServer() {
        JsonNode liveness = webClient.get().uri("http://127.0.0.1:" + port + "/actuator/health/liveness")
            .retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(10));
        assertThat(liveness).isNotNull();
        assertThat(liveness.path("status").asText()).isEqualTo("UP");
    }

    @Test
    void retiredRoutesRespectDeviceAuthAndRemainingKnowledgeRoutesUseTheSameJsonContract() throws Exception {
        String detail = "/v1/knowledge/drug-instructions/SYNTHETIC";
        HttpResponse<String> unauthorized = http.send(request(detail).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(unauthorized.statusCode()).isEqualTo(401);
        assertThat(mapper.readTree(unauthorized.body()).path("code").asText()).isEqualTo("AUTH-401");

        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair keys = generator.generateKeyPair();
        AiDevice device = new AiDevice();
        device.setIdDevice("synthetic-device");
        device.setIdOrg("synthetic-org");
        device.setDevicePublicKey(Base64.getEncoder().encodeToString(keys.getPublic().getEncoded()));
        when(deviceService.findActiveByToken("synthetic-token")).thenReturn(device);

        for (HttpResponse<String> removed : java.util.List.of(
                signed(keys, "GET", detail, ""),
                signed(keys, "POST", "/v1/knowledge/drug-instructions/search", "{}"))) {
            assertThat(removed.statusCode()).isEqualTo(404);
            JsonNode error = mapper.readTree(removed.body());
            assertThat(error.path("code").asText()).isEqualTo("HTTP-404");
            assertThat(error.has("data")).isFalse();
        }

        HttpResponse<String> retained = signed(keys, "GET", "/v1/knowledge/collections", "");
        assertThat(retained.statusCode()).isEqualTo(200);
        JsonNode collectionResponse = mapper.readTree(retained.body());
        assertThat(collectionResponse.path("code").asText()).isEqualTo("0");
        assertThat(collectionResponse.at("/data/enabled").isBoolean()).isTrue();
        assertThat(collectionResponse.at("/data/enabled").booleanValue()).isFalse();
        assertThat(collectionResponse.at("/data/collections").isArray()).isTrue();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
    }

    private HttpResponse<String> signed(KeyPair keys, String method, String path, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        String stamp = Long.toString(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(keys.getPrivate());
        signer.update(String.join("\n", method, path, stamp, nonce, hash, "").getBytes(StandardCharsets.UTF_8));
        HttpRequest signed = request(path).method(method, HttpRequest.BodyPublishers.ofByteArray(bytes))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer synthetic-token")
            .header("X-Timestamp", stamp).header("X-Nonce", nonce).header("X-Body-SHA256", hash)
            .header("X-Signature", Base64.getEncoder().encodeToString(signer.sign())).build();
        return http.send(signed, HttpResponse.BodyHandlers.ofString());
    }
}
