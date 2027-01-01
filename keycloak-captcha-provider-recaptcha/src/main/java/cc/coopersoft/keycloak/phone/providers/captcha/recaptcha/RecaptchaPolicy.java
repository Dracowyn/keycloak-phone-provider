package cc.coopersoft.keycloak.phone.providers.captcha.recaptcha;

import com.fasterxml.jackson.databind.JsonNode;
import org.keycloak.Config;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** 工厂初始化时解析一次；只信任 siteverify 返回的主机名和分数。 */
final class RecaptchaPolicy {
    final String secret;
    private final Set<String> allowedHostnames;
    private final double minScore;
    private final boolean requireScore;

    RecaptchaPolicy(Config.Scope config) {
        secret = config.get("secret");
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("缺少 secret");
        }
        String hosts = config.get("allowedHostnames");
        allowedHostnames = hosts == null ? Set.of() : Arrays.stream(hosts.split(","))
                .map(String::strip)
                .filter(host -> !host.isEmpty())
                .map(host -> host.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        if (allowedHostnames.isEmpty()) {
            throw new IllegalArgumentException("缺少 allowed-hostnames");
        }
        String raw = config.get("minScore");
        requireScore = raw != null;
        minScore = requireScore ? parseScore(raw) : 0.5;
    }

    private static double parseScore(String raw) {
        try {
            BigDecimal score = new BigDecimal(raw.strip());
            if (score.signum() >= 0 && score.compareTo(BigDecimal.ONE) <= 0) {
                return score.doubleValue();
            }
        } catch (NumberFormatException ignored) {
            // 不把原始配置值写入日志。
        }
        throw new IllegalArgumentException("min-score 必须是 0 到 1 之间的数字");
    }

    boolean accepts(JsonNode response) {
        if (response == null || !response.path("success").booleanValue()) {
            return false;
        }
        String host = response.path("hostname").textValue();
        if (host == null || !allowedHostnames.contains(host.toLowerCase(Locale.ROOT))) {
            return false;
        }
        JsonNode score = response.get("score");
        if (score == null) {
            // v2 不返回分数。显式设置了阈值或响应带 v3 的 action 时不允许降级。
            return !requireScore && !response.has("action");
        }
        return score.isNumber() && score.doubleValue() >= minScore && score.doubleValue() <= 1;
    }
}
