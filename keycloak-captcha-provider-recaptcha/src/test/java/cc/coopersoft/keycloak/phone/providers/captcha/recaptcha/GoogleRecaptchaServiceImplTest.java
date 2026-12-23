package cc.coopersoft.keycloak.phone.providers.captcha.recaptcha;

import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.core.MultivaluedHashMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.keycloak.Config;
import org.keycloak.util.JsonSerialization;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GoogleRecaptchaServiceImplTest {

    private static final String HOSTS = " a.example.org, LOGIN.example.org ";

    @Test
    @DisplayName("缺少密钥、白名单为空或阈值不合法时拒绝验证，不请求 siteverify")
    void invalidConfigRejectsBeforeHttp() {
        var form = new MultivaluedHashMap<String, String>();
        form.putSingle(GoogleRecaptchaServiceImpl.G_RECAPTCHA_RESPONSE, "token");
        for (String value : List.of("", " ", "NaN", "Infinity", "bad", "-0.1", "1.01")) {
            assertRejectedBeforeHttp(Map.of("secret", "test", "allowedHostnames", HOSTS, "minScore", value), form);
        }
        assertRejectedBeforeHttp(Map.of("allowedHostnames", HOSTS), form);
        assertRejectedBeforeHttp(Map.of("secret", "  ", "allowedHostnames", HOSTS), form);
        assertRejectedBeforeHttp(Map.of("secret", "test"), form);
        assertRejectedBeforeHttp(Map.of("secret", "test", "allowedHostnames", " , , "), form);
        assertRejectedBeforeHttp(Map.of("secret", "test", "allowedHostnames", HOSTS), new MultivaluedHashMap<>());
    }

    private static void assertRejectedBeforeHttp(Map<String, String> config, MultivaluedHashMap<String, String> form) {
        var factory = new GoogleRecaptchaServiceProviderFactory();
        factory.init(scope(config));
        // null session：访问 HTTP provider 就会失败。
        assertThat(factory.create(null).verify(form, "guest")).isFalse();
    }

    @Test
    @DisplayName("v2 要求成功且主机名精确匹配，白名单忽略大小写但不放行子域、相似域和缺失值")
    void checksSuccessAndExactHostname() {
        var policy = new RecaptchaPolicy(scope(Map.of("secret", "test", "allowedHostnames", HOSTS)));
        assertThat(policy.accepts(success().put("hostname", "A.EXAMPLE.ORG"))).isTrue();
        assertThat(policy.accepts(success().put("success", false))).isFalse();
        assertThat(policy.accepts(success().put("success", "true"))).isFalse();
        assertThat(policy.accepts(success().without("hostname"))).isFalse();
        assertThat(policy.accepts(success().put("hostname", 42))).isFalse();
        for (String host : List.of("", "example.org", "x.a.example.org", "a.example.org.evil", "https://a.example.org")) {
            assertThat(policy.accepts(success().put("hostname", host).put("score", 1))).as(host).isFalse();
        }
    }

    @Test
    @DisplayName("v3 分数到阈值才通过，不能用缺失、非数字或越界分数降级到 v2")
    void checksScoreAndRequiresItWhenConfigured() {
        var policy = new RecaptchaPolicy(scope(Map.of("secret", "test", "allowedHostnames", HOSTS, "minScore", "0.8")));
        assertThat(policy.accepts(success().put("score", 0.8))).isTrue();
        assertThat(policy.accepts(success().put("score", 1))).isTrue();
        assertThat(policy.accepts(success())).isFalse();
        assertThat(policy.accepts(success().putNull("score"))).isFalse();
        assertThat(policy.accepts(success().put("score", "0.99"))).isFalse();
        for (double score : List.of(0.79, -1d, 1.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThat(policy.accepts(success().put("score", score))).as("score=%s", score).isFalse();
        }
        var defaults = new RecaptchaPolicy(scope(Map.of("secret", "test", "allowedHostnames", HOSTS)));
        assertThat(defaults.accepts(success().put("score", 0.49))).isFalse();
        assertThat(defaults.accepts(success().put("score", 0.5))).isTrue();
        assertThat(defaults.accepts(success().put("action", "sms"))).isFalse();
        assertThat(defaults.accepts(success().putNull("score"))).isFalse();
    }

    private static ObjectNode success() {
        return JsonSerialization.mapper.createObjectNode().put("success", true).put("hostname", "login.example.org");
    }

    /** 只支持 {@code get(key)} 的配置桩，未配置的键返回 {@code null}。 */
    private static Config.Scope scope(Map<String, String> values) {
        return (Config.Scope) Proxy.newProxyInstance(Config.Scope.class.getClassLoader(),
                new Class<?>[]{Config.Scope.class}, (proxy, method, args) -> {
                    if ("get".equals(method.getName()) && args.length == 1) {
                        return values.get((String) args[0]);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
