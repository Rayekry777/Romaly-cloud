package com.roamly.product;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ray.mapper.VoucherProductMapper;
import java.util.Arrays;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.Test;

/** 锁定MySQL按赋值顺序计算时的售罄判断，避免无符号库存二次扣减。 */
class VoucherProductMapperSqlTest {
    @Test
    void decidesSoldOutFromThePreDeductionStock() throws Exception {
        Update update = VoucherProductMapper.class
                .getMethod("reserveStock", Long.class, Integer.class, Integer.class)
                .getAnnotation(Update.class);
        String sql = String.join(" ", Arrays.asList(update.value())).replaceAll("\\s+", " ");
        int statusAssignment = sql.indexOf("SET sale_status=CASE WHEN available_stock=#{quantity}");
        int stockAssignment = sql.indexOf("available_stock=available_stock-#{quantity}");
        assertTrue(statusAssignment >= 0 && stockAssignment > statusAssignment,
                "售罄状态必须基于扣减前库存计算，再执行无符号库存扣减");
        assertTrue(sql.contains("version=#{expectedVersion}"), "预占必须拒绝过期价格快照版本");
    }
}
