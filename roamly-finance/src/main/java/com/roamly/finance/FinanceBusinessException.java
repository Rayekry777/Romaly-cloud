package com.roamly.finance;

/** 可安全返回给内部调用方的资金业务错误。 */
public class FinanceBusinessException extends RuntimeException {
    private final int status;
    private final String code;

    /** 创建带稳定HTTP状态和业务错误码的异常。 */
    public FinanceBusinessException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    /** 返回HTTP状态码。 */
    public int status() { return status; }
    /** 返回稳定业务错误码。 */
    public String code() { return code; }

    /** 创建409业务冲突。 */
    public static FinanceBusinessException conflict(String code, String message) {
        return new FinanceBusinessException(409, code, message);
    }
}
