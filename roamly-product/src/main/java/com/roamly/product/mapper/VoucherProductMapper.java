package com.roamly.product.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.roamly.product.entity.VoucherProduct;
import org.apache.ibatis.annotations.Mapper;
import java.util.Map;
import java.util.List;
import org.apache.ibatis.annotations.MapKey;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface VoucherProductMapper extends BaseMapper<VoucherProduct> {
    /** 一次取得本次展示的所有套餐属性，未维护的商品不生成推断值。 */
    @MapKey("productId")
    @Select("""
            <script>
            SELECT product_id AS productId, min_people AS minPeople, max_people AS maxPeople,
                   spice_level AS spiceLevel, serving_temperature AS servingTemperature, source
            FROM product_dining_fact WHERE product_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    Map<Long, DiningRow> diningFacts(@Param("ids") List<Long> ids);

    /** 商品餐饮事实投影，不包含商户私有资料。 */
    record DiningRow(Long productId, Integer minPeople, Integer maxPeople, String spiceLevel,
            String servingTemperature, String source) {}

    @Select("SELECT * FROM voucher_product WHERE id=#{productId}")
    VoucherProduct findTradeSnapshot(@Param("productId") Long productId);

    @Update("""
            UPDATE voucher_product
            SET sale_status=CASE WHEN available_stock=#{quantity} THEN 'SOLD_OUT' ELSE sale_status END,
                available_stock=available_stock-#{quantity},
                version=version+1
            WHERE id=#{productId}
              AND review_status='APPROVED'
              AND sale_status='ON_SALE'
              AND available_stock>=#{quantity}
              AND (#{expectedVersion} IS NULL OR version=#{expectedVersion})
              AND (sale_begin_time IS NULL OR sale_begin_time<=CURRENT_TIMESTAMP)
              AND (sale_end_time IS NULL OR sale_end_time>=CURRENT_TIMESTAMP)
            """)
    int reserveStock(@Param("productId") Long productId, @Param("quantity") Integer quantity,
            @Param("expectedVersion") Integer expectedVersion);

    @Update("""
            UPDATE voucher_product
            SET available_stock=available_stock+#{quantity},
                sale_status=CASE WHEN sale_status='SOLD_OUT' THEN 'ON_SALE' ELSE sale_status END,
                version=version+1
            WHERE id=#{productId}
            """)
    int restoreStock(@Param("productId") Long productId, @Param("quantity") Integer quantity);

    @Update("""
            UPDATE voucher_product
            SET sold_count=sold_count+#{quantity}, version=version+1
            WHERE id=#{productId}
            """)
    int confirmSold(@Param("productId") Long productId, @Param("quantity") Integer quantity);
}
