package com.roamly.merchant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.experimental.Accessors;

/** merchant只保存点评与platform媒体ID的有序逻辑关系。 */
@Data
@Accessors(chain = true)
@TableName("shop_review_media")
public class ShopReviewMedia {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long reviewId;
    private Long mediaAssetId;
    private Integer sort;
    private LocalDateTime createTime;
}
