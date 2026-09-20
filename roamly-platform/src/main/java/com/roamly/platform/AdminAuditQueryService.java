package com.roamly.platform;

import com.roamly.api.identity.AdminAuthority;

/** 已认证管理员按原权限读取不可变审计事实。 */
public interface AdminAuditQueryService {
    /** 检查AUDIT_READ后返回时间/ID倒序分页，不包含其他域信息。 */
    PageResult<AdminAuditLogVO> list(AdminAuthority authority, int page, int size);
}
