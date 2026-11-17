package com.roamly.merchant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.io.Serializable;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.experimental.Accessors;

/** 商户员工短时邀请持久化事实。 */
@Data
@Accessors(chain = true)
@TableName("merchant_staff_invitation")
public class MerchantStaffInvitation implements Serializable {
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    private Long shopId;
    private Long inviterAccountId;
    private String credentialDigest;
    private String targetPhone;
    private String targetRole;
    private String status;
    private LocalDateTime expireTime;
    private LocalDateTime acceptedTime;
    private LocalDateTime revokedTime;
    private Long acceptedAccountId;
    private String issueIdempotencyKey;
    private String issueRequestFingerprint;
    private String acceptanceIdempotencyKey;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
