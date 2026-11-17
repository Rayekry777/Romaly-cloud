package com.roamly.support.utils;

import com.roamly.support.exception.SupportBusinessException;

/** 处理跨端字符串ID，避免JSON大整数精度风险。 */
public final class SupportIds {
    private SupportIds() {}

    /** 解析正整数字符串ID。 */
    public static long parse(String value, String field) {
        try {
            if (value == null || value.isBlank()) {
                throw new NumberFormatException();
            }
            long parsed = Long.parseLong(value);
            if (parsed <= 0) {
                throw new NumberFormatException();
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw SupportBusinessException.badRequest(
                    "INVALID_ID", field + "必须是正整数字符串");
        }
    }

    /** 解析可空正整数字符串ID。 */
    public static Long parseNullable(String value, String field) {
        return value == null || value.isBlank() ? null : parse(value, field);
    }

    /** 将可空Long安全输出为字符串。 */
    public static String format(Long value) {
        return value == null ? null : value.toString();
    }
}
