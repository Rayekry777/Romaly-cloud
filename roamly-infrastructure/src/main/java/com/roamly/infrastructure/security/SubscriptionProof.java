package com.roamly.infrastructure.security;

import java.time.Clock;
import org.springframework.jdbc.core.JdbcTemplate;

/** 只校验身份服务的订阅事实查询，按目标服务和路径验签。 */
public final class SubscriptionProof {
    private SubscriptionProof() {}
    public static boolean accept(JdbcTemplate db, String service, String key, String path,
                                 String id, String trace, String token) {
        if (key.isBlank() || token == null || !token.startsWith("v1.sub.")) return false;
        var request = new ServiceRequestProof.Request("roamly-" + service, "roamly-identity", "GET",
                path, null, id, trace, null, null, null,null);
        String nonce = ServiceRequestProof.verify(token, ServiceRequestProof.publicKey(key), request, Clock.systemUTC());
        if (nonce == null) return false;
        db.update("DELETE FROM subscription_nonce WHERE seen_at < NOW() - INTERVAL 2 MINUTE LIMIT 100");
        return db.update("INSERT IGNORE INTO subscription_nonce(nonce) VALUES (?)", nonce) == 1;
    }
}
