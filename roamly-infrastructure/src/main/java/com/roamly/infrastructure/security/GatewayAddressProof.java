package com.roamly.infrastructure.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 网关连接地址的短期签名协议；不授予消费者身份或内部业务调用权限。 */
public final class GatewayAddressProof {
    public static final String ADDRESS = "X-Roamly-Internal-Client-Address";
    public static final String PROOF = "X-Roamly-Internal-Client-Proof";
    public static final String REQUEST_ID = "X-Roamly-Request-Id";
    public static final long WINDOW_SECONDS = 30;
    private final byte[] key;
    private final Clock clock;

    /** 从独立的256位十六进制密钥构建签名器，拒绝缺失或弱默认值。 */
    public GatewayAddressProof(String secret, Clock clock) {
        if (secret == null || !secret.matches("[a-fA-F0-9]{64}")) {
            throw new IllegalArgumentException("Gateway forwarding key must be 32 random bytes encoded as hex");
        }
        this.key = HexFormat.of().parseHex(secret);
        this.clock = java.util.Objects.requireNonNull(clock);
    }

    /** 绑定下游实际路径、查询串、请求ID及Bearer，防止跨请求挪用地址证明。 */
    public String sign(String method, String path, String query, String address, String requestId, String authorization) {
        String prefix = clock.instant().getEpochSecond() + "." + UUID.randomUUID();
        return prefix + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(
            mac(message(prefix, method, path, query, address, requestId, authorization)));
    }

    /** 校验签名与时间窗，返回供接收端原子去重的随机nonce；失败返回null。 */
    public String verify(String proof, String method, String path, String query, String address,
                         String requestId, String authorization) {
        if (proof == null || proof.length() > 160 || address == null || address.length() > 80
                || !address.matches("[0-9a-fA-F:.%]+") || requestId == null
                || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) return null;
        String[] fields = proof.split("\\.", -1);
        if (fields.length != 3 || !fields[0].matches("[0-9]{1,12}")
                || !fields[1].matches("[0-9a-f-]{36}")) return null;
        try {
            long timestamp = Long.parseLong(fields[0]);
            long now = clock.instant().getEpochSecond();
            if (timestamp < now - WINDOW_SECONDS || timestamp > now + WINDOW_SECONDS) return null;
            byte[] expected = mac(message(fields[0] + "." + fields[1], method, path, query,
                address, requestId, authorization));
            return MessageDigest.isEqual(expected, Base64.getUrlDecoder().decode(fields[2])) ? fields[1] : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private String message(String prefix, String method, String path, String query, String address,
                           String requestId, String authorization) {
        // Encode each field independently so user-controlled delimiters cannot create equivalent messages.
        return java.util.stream.Stream.of("roamly-gateway-address-v1", prefix, method, path, query,
                address, requestId, authorization)
            .map(value -> Base64.getUrlEncoder().withoutPadding().encodeToString(
                (value == null ? "" : value).getBytes(StandardCharsets.UTF_8)))
            .collect(java.util.stream.Collectors.joining("."));
    }

    private byte[] mac(String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Required HmacSHA256 is unavailable", exception);
        }
    }
}
