package top.militai.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
    "gateway.auth.enabled=true",
    "gateway.auth.api-keys="
            + "docrag-key:frontend:docrag:invoke|record;"
            + "invest-key:analyst:invest-opt-engine:invoke;"
            + "rate-key:rate-user:any2md:record;"
            + "admin-key:admin:*:*",
    "gateway.auth.jwt-secret=0123456789abcdef0123456789abcdef",
    "gateway.auth.jwt-issuer=militai",
    "gateway.rate-limit.limit=2"
})
@AutoConfigureMockMvc
class AuthApiTest {
    private static final String JWT_SECRET = "0123456789abcdef0123456789abcdef";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ToolCallRepository repository;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    private String payload(String tool, String caller) {
        return "{\"tool\":\"" + tool + "\",\"action\":\"convert\",\"status\":\"success\","
                + "\"latencyMs\":12,\"caller\":\"" + caller + "\"}";
    }

    private static String base64Url(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private String jwt(Object payload, String secret) throws Exception {
        String header = base64Url("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String body = base64Url(objectMapper.writeValueAsBytes(payload));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = base64Url(mac.doFinal((header + "." + body).getBytes(StandardCharsets.UTF_8)));
        return header + "." + body + "." + signature;
    }

    @Test
    void writeEndpointsRequireCredentials() throws Exception {
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .content(payload("docrag", "spoofed")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
        mvc.perform(post("/api/tools/docrag/invoke").contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .header("X-API-Key", "wrong-key")
                        .content(payload("docrag", "spoofed")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_credentials"));
        assertThat(repository.findAll()).isEmpty();
    }

    @Test
    void authenticatedSubjectIsUsedForCallerAndRateLimit() throws Exception {
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .header("X-API-Key", "rate-key")
                        .content(payload("any2md", "spoof-one")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.caller").value("rate-user"));
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .header("X-API-Key", "rate-key")
                        .content(payload("any2md", "spoof-two")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.caller").value("rate-user"));
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .header("X-API-Key", "rate-key")
                        .content(payload("any2md", "spoof-three")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value("rate_limited"));

        assertThat(repository.findAll()).hasSize(2)
                .allSatisfy(call -> assertThat(call.getCaller()).isEqualTo("rate-user"));
    }

    @Test
    void apiKeyCannotAccessToolsOutsideWhitelist() throws Exception {
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .header("X-API-Key", "docrag-key")
                        .content(payload("invest-opt-engine", "frontend")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));
        mvc.perform(post("/api/tools/invest-opt-engine/invoke").contentType(MediaType.APPLICATION_JSON)
                        .header("X-API-Key", "docrag-key")
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));
        assertThat(repository.findAll()).isEmpty();
    }

    @Test
    void apiKeyCanInvokeOnlyWhitelistedToolAndCallerIsSubject() throws Exception {
        mvc.perform(post("/api/tools/docrag/invoke").contentType(MediaType.APPLICATION_JSON)
                        .header("X-API-Key", "docrag-key")
                        .header("X-Caller", "spoofed")
                        .content("{}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("upstream_not_configured"));
        assertThat(repository.findAll()).singleElement().satisfies(call -> {
            assertThat(call.getTool()).isEqualTo("docrag");
            assertThat(call.getCaller()).isEqualTo("frontend");
            assertThat(call.getStatus()).isEqualTo("failed");
        });
    }

    @Test
    void validJwtAuthenticatesWithScopedClaims() throws Exception {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", "jwt-user");
        claims.put("iss", "militai");
        claims.put("exp", Instant.now().getEpochSecond() + 60);
        claims.put("tools", List.of("docrag"));
        claims.put("ops", List.of("record"));
        String token = jwt(claims, JWT_SECRET);

        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + token)
                        .content(payload("docrag", "spoofed")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.caller").value("jwt-user"));
        mvc.perform(post("/api/tools/docrag/invoke").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + token)
                        .content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidExpiredAndWrongIssuerJwtsAreRejected() throws Exception {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", "jwt-user");
        claims.put("iss", "militai");
        claims.put("tools", List.of("*"));
        claims.put("ops", List.of("*"));

        claims.put("exp", Instant.now().getEpochSecond() + 60);
        String wrongSignature = jwt(claims, "another-secret-that-is-at-least-32-bytes");
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + wrongSignature)
                        .content(payload("docrag", "spoofed")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_credentials"));

        claims.put("exp", Instant.now().getEpochSecond() - 1);
        String expired = jwt(claims, JWT_SECRET);
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + expired)
                        .content(payload("docrag", "spoofed")))
                .andExpect(status().isUnauthorized());

        claims.put("exp", Instant.now().getEpochSecond() + 60);
        claims.put("iss", "someone-else");
        String wrongIssuer = jwt(claims, JWT_SECRET);
        mvc.perform(post("/api/calls").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + wrongIssuer)
                        .content(payload("docrag", "spoofed")))
                .andExpect(status().isUnauthorized());
        assertThat(repository.findAll()).isEmpty();
    }
}
