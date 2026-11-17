package com.ray.service;

import com.ray.enums.AdminRole;
import com.ray.enums.AdminStatus;
import com.ray.result.PageResult;
import com.ray.vo.AdminUserVO;

/** 拥有账号治理权限的管理员可执行的只读查询。 */
public interface AdminUserQueryService {
    /** 按关键字、角色、状态筛选并按ID升序分页。 */
    PageResult<AdminUserVO> list(String keyword, AdminRole role, AdminStatus status, int page, int size);
    /** 校验治理权限后解析正整数ID并查询资料。 */
    AdminUserVO get(String adminUserId);
}
