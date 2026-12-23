package cc.coopersoft.keycloak.phone.providers.spi.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.keycloak.models.SingleUseObjectProvider;

import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class SmsSendRateLimiterTest {
    private final Map<String, Long> expiry = new ConcurrentHashMap<>();
    private long now;
    private final SingleUseObjectProvider store = (SingleUseObjectProvider) Proxy.newProxyInstance(
            SingleUseObjectProvider.class.getClassLoader(), new Class<?>[]{SingleUseObjectProvider.class},
            (proxy, method, args) -> {
                if (!method.getName().equals("putIfAbsent")) {
                    throw new UnsupportedOperationException(method.getName());
                }
                String key = (String) args[0];
                expiry.computeIfPresent(key, (k, end) -> end <= now ? null : end);
                return expiry.putIfAbsent(key, now + (long) args[1]) == null;
            });

    @Test
    @DisplayName("并发换会话仍受 IP 额度约束，匿名请求也计入，其他 realm 独立")
    void concurrentSendsCannotOverspendIpQuota() {
        var limiter = new SmsSendRateLimiter(60, 3, 2);
        long passed = IntStream.range(0, 16).parallel()
                .filter(i -> limiter.tryAcquire(store, "one", "192.0.2.1", "session-" + i)).count();
        assertThat(passed).isEqualTo(3);
        assertThat(limiter.tryAcquire(store, "one", "192.0.2.1", null)).isFalse();
        assertThat(limiter.tryAcquire(store, "two", "192.0.2.1", null)).isTrue();
    }

    @Test
    @DisplayName("同一会话换 IP 共用额度，窗口内各次发送按各自时间释放，超限不续期")
    void rollingWindowTracksEachSendIndependently() {
        var limiter = new SmsSendRateLimiter(30, 5, 2);
        assertThat(limiter.tryAcquire(store, "r", "192.0.2.1", "a")).isTrue();
        now = 10;
        assertThat(limiter.tryAcquire(store, "r", "192.0.2.2", "a")).isTrue();
        now = 29;
        assertThat(limiter.tryAcquire(store, "r", "192.0.2.3", "a")).isFalse();
        assertThat(limiter.tryAcquire(store, "r", "192.0.2.3", "b")).isTrue();
        now = 30;
        assertThat(limiter.tryAcquire(store, "r", "192.0.2.3", "a")).isTrue();
        assertThat(limiter.tryAcquire(store, "r", "192.0.2.3", "a")).isFalse();
        now = 40;
        assertThat(limiter.tryAcquire(store, "r", "192.0.2.3", "a")).isTrue();
    }

    @Test
    @DisplayName("没有会话的请求不会共用一份会话额度，IPv6 等价写法与映射地址按同一 IP 计数")
    void anonymousRequestsUseNormalizedAddress() {
        var limiter = new SmsSendRateLimiter(10, 1, 1);
        assertThat(limiter.tryAcquire(store, "r", "2001:db8::1", null)).isTrue();
        assertThat(limiter.tryAcquire(store, "r", "2001:0DB8:0:0:0:0:0:1", null)).isFalse();
        assertThat(limiter.tryAcquire(store, "r", "192.0.2.1", null)).isTrue();
        assertThat(limiter.tryAcquire(store, "r", "::ffff:192.0.2.1", null)).isFalse();
        now = 10;
        assertThat(limiter.tryAcquire(store, "r", "192.0.2.1", null)).isTrue();
    }
}
