package top.militai.gateway;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "gateway.auth")
public class AuthProperties {
    private boolean enabled = true;
    /**
     * API key whitelist. Entries are separated by ';', fields by ':' and list values by '|':
     * {@code key:subject:tools:ops}, for example
     * {@code dev-docrag-key:frontend:docrag:invoke|record;admin-key:admin:*:*}.
     * A tool or op of '*' grants everything.
     */
    private String apiKeys = "";
    /** Optional HS256 secret for JWT bearer tokens. Blank disables JWT authentication. */
    private String jwtSecret = "";
    private String jwtIssuer = "militai";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getApiKeys() {
        return apiKeys;
    }

    public void setApiKeys(String apiKeys) {
        this.apiKeys = apiKeys == null ? "" : apiKeys;
    }

    public String getJwtSecret() {
        return jwtSecret;
    }

    public void setJwtSecret(String jwtSecret) {
        this.jwtSecret = jwtSecret == null ? "" : jwtSecret;
    }

    public String getJwtIssuer() {
        return jwtIssuer;
    }

    public void setJwtIssuer(String jwtIssuer) {
        this.jwtIssuer = jwtIssuer == null ? "" : jwtIssuer;
    }
}
