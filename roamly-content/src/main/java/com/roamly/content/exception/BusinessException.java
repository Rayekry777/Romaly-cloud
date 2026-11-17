package com.roamly.content.exception;

/** A business failure that may safely cross the public API boundary. */
public class BusinessException extends RuntimeException {
    private final int status;
    private final String code;
    public BusinessException(int status, String code, String message) { super(message); this.status = status; this.code = code; }
    public int status() { return status; }
    public String code() { return code; }
    public static BusinessException badRequest(String code, String message) { return new BusinessException(400, code, message); }
    public static BusinessException notFound(String code, String message) { return new BusinessException(404, code, message); }
}
