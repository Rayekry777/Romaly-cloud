package com.roamly.product.utils.converter;

import com.roamly.product.exception.BusinessException;

/** Converts public string IDs without exposing JSON number precision hazards. */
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
