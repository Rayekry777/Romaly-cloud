package com.roamly.identity;

import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.identity.AdminSummary;

/** 服务调用方可用的管理员权威授权能力。 */
public interface InternalAdminService {
    /** 校验当前管理员会话、状态、改密要求和指定权限，不允许成功降级。 */
    AdminAuthority session(String permission);

    /** 按ID读取历史展示所需的最小管理员摘要，不返回登录字段。 */
    AdminSummary summary(String adminId);
}
