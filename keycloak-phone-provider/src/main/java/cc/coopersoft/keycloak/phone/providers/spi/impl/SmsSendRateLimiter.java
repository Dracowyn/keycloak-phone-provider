package cc.coopersoft.keycloak.phone.providers.spi.impl;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.SingleUseObjectProvider;
import org.keycloak.services.managers.AuthenticationSessionManager;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** 同一 realm 的所有用途共享发送额度，计数不依赖发送记录是否被消费。 */
record SmsSendRateLimiter(int windowSeconds, int ipLimit, int sessionLimit) {

    boolean tryAcquire(KeycloakSession session) {
        var context = session.getContext();
        // 真实 IP 由 Keycloak 的可信代理配置决定；不能直接读取调用方可控的转发头。
        return tryAcquire(session.singleUseObjects(), context.getRealm().getId(),
                context.getConnection().getRemoteAddr(), currentSessionId(session));
    }

    private static String currentSessionId(KeycloakSession session) {
        var context = session.getContext();
        var userSession = context.getUserSession();
        if (userSession != null) {
            return userSession.getId();
        }
        // 登录流程中可直接取父会话；独立 REST 请求由 Keycloak 验签并查找当前 realm 的根会话。
        var authSession = context.getAuthenticationSession();
        var root = authSession != null ? authSession.getParentSession()
                : new AuthenticationSessionManager(session).getCurrentRootAuthenticationSession(context.getRealm());
        return root == null ? null : root.getId();
    }

    boolean tryAcquire(SingleUseObjectProvider store, String realm, String ip, String sessionId) {
        String prefix = "phone-sms-rate:" + realm + ":";
        // 先挡住单会话的重复请求，避免继续消耗同出口其他用户的额度。没有会话也要过 IP 关。
        if (sessionId != null && !claim(store, prefix + "session:" + sessionId + ":", sessionLimit)) {
            return false;
        }
        return claim(store, prefix + "ip:" + addressKey(ip) + ":", ipLimit);
    }

    private static String addressKey(String ip) {
        if (ip == null || ip.isBlank()) {
            return "unknown";
        }
        if (ip.indexOf(':') < 0) {
            return ip;
        }
        try {
            // 仅解析带冒号的地址字面量，不做主机名解析，同时统一 IPv4 映射地址。
            return InetAddress.getByName(ip).getHostAddress();
        } catch (UnknownHostException ignored) {
            return "unknown";
        }
    }

    private boolean claim(SingleUseObjectProvider store, String prefix, int limit) {
        // 每个名额有自己的 TTL。只用跨节点原子占位，不读改写计数器，也不因拒绝或事务回滚续期。
        for (int slot = 0; slot < limit; slot++) {
            if (store.putIfAbsent(prefix + slot, windowSeconds)) {
                return true;
            }
        }
        return false;
    }
}
