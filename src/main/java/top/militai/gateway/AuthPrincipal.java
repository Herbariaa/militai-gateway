package top.militai.gateway;

import java.util.Set;

public record AuthPrincipal(String subject, Set<String> tools, Set<String> ops, String method) {
    public boolean can(String op, String tool) {
        return (ops.contains("*") || ops.contains(op)) && (tools.contains("*") || tools.contains(tool));
    }
}
