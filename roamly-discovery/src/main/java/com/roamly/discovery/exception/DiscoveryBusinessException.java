package com.roamly.discovery.exception;

import org.springframework.http.HttpStatus;

/** A stable public discovery failure with its HTTP status and contract code. */
public final class DiscoveryBusinessException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public DiscoveryBusinessException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static DiscoveryBusinessException badRequest(String code, String message) {
        return new DiscoveryBusinessException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static DiscoveryBusinessException notFound(String code, String message) {
        return new DiscoveryBusinessException(HttpStatus.NOT_FOUND, code, message);
    }

    public static DiscoveryBusinessException unavailable() {
        return new DiscoveryBusinessException(HttpStatus.SERVICE_UNAVAILABLE,
                "MERCHANT_DISCOVERY_AUTHORITY_UNAVAILABLE", "商户发现权威数据暂不可用");
    }
}
