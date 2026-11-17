package com.roamly.platform.event;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;

/** 与单体一致的实时刷新提示；客户端收到后必须回查权威接口。 */
public record RealtimeRefreshEvent(
        String eventId,
        String type,
        String resourceId,
        String shopId,
        String requiredPermission,
        LocalDateTime occurredAt) {
    private static final Map<String, Permission> PERMISSIONS = Map.of(
        "REFUND_UPDATED", new Permission("admin:refund:manage", "REFUND_MANAGE"),
        "SETTLEMENT_UPDATED", new Permission("admin:settlement:manage", "SETTLEMENT_MANAGE"),
        "MERCHANT_REVIEWED", new Permission("admin:merchant-application:review", "MERCHANT_APPLICATION_REVIEW"),
        "PAYMENT_UPDATED", new Permission("admin:trade:read", "TRADE_READ"),
        "VOUCHER_REDEEMED", new Permission("admin:trade:read", "TRADE_READ"),
        "REDEMPTION_REVERSED", new Permission("admin:trade:read", "TRADE_READ"));

    public RealtimeRefreshEvent {
        Objects.requireNonNull(eventId);
        Objects.requireNonNull(resourceId);
        Objects.requireNonNull(occurredAt);
        Permission permission = permission(type);
        if (!permission.external().equals(requiredPermission)) {
            throw new IllegalArgumentException("Realtime permission differs from event type");
        }
    }

    /** 按事件类型构造固定权限的刷新提示。 */
    public static RealtimeRefreshEvent of(String eventId, String type, String resourceId,
            String shopId, LocalDateTime occurredAt) {
        return new RealtimeRefreshEvent(eventId, type, resourceId, shopId,
            permission(type).external(), occurredAt);
    }

    /** 返回服务端连接授权使用的权限码，不对外序列化。 */
    @JsonIgnore
    public String permissionCode() {
        return permission(type).internal();
    }

    static boolean supports(String type) {
        return type != null && PERMISSIONS.containsKey(type);
    }

    private static Permission permission(String type) {
        Permission permission = PERMISSIONS.get(type);
        if (permission == null) throw new IllegalArgumentException("Unsupported realtime event type");
        return permission;
    }

    private record Permission(String external, String internal) { }
}
