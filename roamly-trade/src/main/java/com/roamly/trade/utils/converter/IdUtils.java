package com.roamly.trade.utils.converter;

import com.roamly.trade.exception.BusinessException;

/** 在公开字符串ID和服务内部Long之间执行严格转换。 */
public final class IdUtils {
    private IdUtils() {}

    public static Long parse(String value, String field) {
        try {
            if (value == null || value.isBlank()) throw new NumberFormatException();
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ID", field + "必须是正整数字符串");
        }
    }
}
