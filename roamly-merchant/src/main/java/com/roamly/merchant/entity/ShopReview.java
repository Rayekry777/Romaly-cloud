package com.roamly.merchant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.experimental.Accessors;

/** merchant自有点评事实；消费券ID是创建时的历史快照。 */
@Data
@Accessors(chain = true)
@TableName("shop_review")
public class ShopReview {
    @TableId(value = "id", type = IdType.INPUT)
    private Long id;
    private Long shopId;
    private Long userId;
    private Long verifiedUserVoucherId;
    private Integer score;
    private String content;
    private Integer status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
