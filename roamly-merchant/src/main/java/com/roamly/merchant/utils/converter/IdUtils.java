package com.roamly.merchant.utils.converter;

import com.roamly.merchant.exception.BusinessException;

/** HTTP字符串ID与后端Long ID的唯一转换入口。 */
public final class IdUtils {
    private IdUtils() {}
    /** 将公开字符串ID解析为正Long，失败使用统一业务错误。 */
    public static Long parse(String value,String field) {
        try {
            if(value==null || value.isBlank()) throw new NumberFormatException();
            long parsed=Long.parseLong(value);
            if(parsed<=0) throw new NumberFormatException();
            return parsed;
        } catch(NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ID",field+"必须是正整数字符串");
        }
    }
    /** 将内部Long ID序列化为前端安全字符串。 */
    public static String format(Long value) { return value==null ? null:value.toString(); }
}
