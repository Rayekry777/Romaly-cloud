package com.roamly.merchant.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 入驻公开提交与后台恢复共享的稳定命令键。 */
public final class MerchantApplicationServiceSupport {
    private MerchantApplicationServiceSupport() {}

    public static String bindingKey(Long applicationId, String externalKey) {
        try {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(externalKey.getBytes(StandardCharsets.UTF_8)));
            return "application-bind:" + applicationId + ":" + digest;
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
