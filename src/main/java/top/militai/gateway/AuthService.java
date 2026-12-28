package top.militai.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class AuthService {
    private record ApiKeyEntry(String key, AuthPrincipal principal) {
    }

    private final AuthProperties properties;
    private final ObjectMapper objectMapper;
    private final List<ApiKeyEntry> apiKeys;
    private final byte[] jwtSecret;

    public AuthService(AuthProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.apiKeys = parseApiKeys(properties.getApiKeys());
        String secret = properties.getJwtSecret() == null ? "" : properties.getJwtSecret().trim();
        if (properties.isEnabled() && !secret.isEmpty() && secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("gateway.auth.jwt-secret must be at least 32 bytes for HS256");
        }
        this.jwtSecret = secret.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Returns the authenticated principal, or null when authentication is disabled for local development.
     */
    public AuthPrincipal requireWrite(HttpServletRequest request) {
        if (!properties.isEnabled()) {
            return null;
        }
        String apiKey = request.getHeader("X-API-Key");
        AuthPrincipal principal;
        if (apiKey != null && !apiKey.isBlank()) {
            principal = authenticateApiKey(apiKey.trim());
        } else {
            String authorization = request.getHeader("Authorization");
            if (authorization == null || !authorization.startsWith("Bearer ")) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized", "missing API key or bearer token");
            }
            principal = authenticateJwt(authorization.substring("Bearer ".length()).trim());
        }
        return principal;
    }

    public void require(String op, String tool, AuthPrincipal principal) {
        if (!properties.isEnabled()) {
            return;
        }
        if (principal == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized", "authentication required");
        }
        if (!principal.can(op, tool)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "forbidden",
                    "principal '" + principal.subject() + "' cannot " + op + " tool '" + tool + "'");
        }
    }

    private AuthPrincipal authenticateApiKey(String presented) {
        for (ApiKeyEntry entry : apiKeys) {
            if (MessageDigest.isEqual(
                    entry.key().getBytes(StandardCharsets.UTF_8),
                    presented.getBytes(StandardCharsets.UTF_8))) {
                return entry.principal();
            }
        }
        throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid_credentials", "invalid API key");
    }

    private AuthPrincipal authenticateJwt(String token) {
        if (jwtSecret.length == 0) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid_credentials", "JWT authentication is not configured");
        }
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) {
                throw new IllegalArgumentException("malformed token");
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(jwtSecret, "HmacSHA256"));
            byte[] expected = mac.doFinal((parts[0] + "." + parts[1]).getBytes(StandardCharsets.UTF_8));
            byte[] actual = Base64.getUrlDecoder().decode(parts[2]);
            if (!MessageDigest.isEqual(expected, actual)) {
                throw new IllegalArgumentException("bad signature");
            }
            JsonNode header = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[0]));
            if (!"HS256".equals(header.path("alg").asText())) {
                throw new IllegalArgumentException("unsupported algorithm");
            }
            JsonNode payload = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[1]));
            String subject = payload.path("sub").asText("").trim();
            if (subject.isEmpty()) {
                throw new IllegalArgumentException("missing subject");
            }
            JsonNode exp = payload.get("exp");
            if (exp == null || !exp.isNumber() || Instant.now().getEpochSecond() >= exp.asLong()) {
                throw new IllegalArgumentException("expired or missing exp");
            }
            JsonNode nbf = payload.get("nbf");
            if (nbf != null && nbf.isNumber() && Instant.now().getEpochSecond() < nbf.asLong()) {
                throw new IllegalArgumentException("not yet valid");
            }
            String issuer = properties.getJwtIssuer();
            if (issuer != null && !issuer.isBlank() && !issuer.equals(payload.path("iss").asText())) {
                throw new IllegalArgumentException("issuer mismatch");
            }
            Set<String> tools = readClaim(payload, "tools");
            Set<String> ops = readClaim(payload, "ops");
            return new AuthPrincipal(subject, Set.copyOf(tools), Set.copyOf(ops), "jwt");
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid_credentials", "invalid bearer token");
        }
    }

    private static Set<String> readClaim(JsonNode payload, String name) {
        Set<String> values = new LinkedHashSet<>();
        JsonNode claim = payload.get(name);
        if (claim == null) {
            return values;
        }
        if (claim.isArray()) {
            for (JsonNode item : claim) {
                addValues(values, item.asText());
            }
        } else {
            addValues(values, claim.asText());
        }
        return values;
    }

    private static void addValues(Set<String> values, String raw) {
        if (raw == null) {
            return;
        }
        for (String value : raw.trim().split("[\\s,|]+")) {
            if (!value.isBlank()) {
                values.add(value);
            }
        }
    }

    private static List<ApiKeyEntry> parseApiKeys(String raw) {
        List<ApiKeyEntry> entries = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return entries;
        }
        for (String line : raw.split(";")) {
            String item = line.trim();
            if (item.isEmpty()) {
                continue;
            }
            String[] fields = item.split(":", -1);
            if (fields.length != 4 || fields[0].isBlank() || fields[1].isBlank()) {
                throw new IllegalStateException(
                        "invalid gateway.auth.api-keys entry; expected key:subject:tools:ops");
            }
            Set<String> tools = splitPermissions(fields[2]);
            Set<String> ops = splitPermissions(fields[3]);
            if (tools.isEmpty() || ops.isEmpty()) {
                throw new IllegalStateException(
                        "gateway.auth.api-keys tool/op whitelist must not be empty");
            }
            entries.add(new ApiKeyEntry(fields[0].trim(), new AuthPrincipal(
                    fields[1].trim(), Set.copyOf(tools), Set.copyOf(ops), "api_key")));
        }
        return List.copyOf(entries);
    }

    private static Set<String> splitPermissions(String raw) {
        Set<String> values = new LinkedHashSet<>();
        for (String part : raw.split("\\|")) {
            String value = part.trim();
            if (!value.isEmpty()) {
                values.add(value);
            }
        }
        return values;
    }
}
