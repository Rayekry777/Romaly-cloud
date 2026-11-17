package com.roamly.support.exception;

/** 可安全返回给客服接口调用方的稳定业务错误。 */
public class SupportBusinessException extends RuntimeException {
    private final int status;
    private final String code;

    /** 创建带稳定HTTP状态和业务错误码的异常。 */
    public SupportBusinessException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    /** 返回HTTP状态码。 */
    public int status() {
        return status;
    }

    /** 返回稳定业务错误码。 */
    public String code() {
        return code;
    }

    /** 创建400请求错误。 */
    public static SupportBusinessException badRequest(String code, String message) {
        return new SupportBusinessException(400, code, message);
    }

    /** 创建401认证错误。 */
    public static SupportBusinessException unauthorized(String code, String message) {
        return new SupportBusinessException(401, code, message);
    }

    /** 创建404资源隐藏错误。 */
    public static SupportBusinessException notFound(String code, String message) {
        return new SupportBusinessException(404, code, message);
    }

    /** 创建409业务状态冲突。 */
    public static SupportBusinessException conflict(String code, String message) {
        return new SupportBusinessException(409, code, message);
    }
}
