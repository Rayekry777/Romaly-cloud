package com.roamly.platform.service.impl;

import com.roamly.platform.service.AdminAuditQueryService;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.AdminAuditRepository;
import com.roamly.platform.result.PageResult;
import com.roamly.platform.vo.AdminAuditLogVO;

import com.roamly.api.identity.AdminAuthority;
import org.springframework.stereotype.Service;

/** 保留原审计权限与页码规则，以本服务Repository读取事实。 */
@Service
public class AdminAuditQueryServiceImpl implements AdminAuditQueryService {
    private final AdminAuditRepository repository;
    public AdminAuditQueryServiceImpl(AdminAuditRepository repository) { this.repository = repository; }

    /** 权威摘要必须由请求入口产生，外部角色头不参与授权。 */
    @Override
    public PageResult<AdminAuditLogVO> list(AdminAuthority authority, int page, int size) {
        if (authority == null || !authority.permissions().contains("AUDIT_READ"))
            throw BusinessException.forbidden("ADMIN_FORBIDDEN", "当前管理员无权执行该操作");
        if (page < 1 || size < 1 || size > 100)
            throw BusinessException.badRequest("INVALID_PAGE", "page 必须大于等于1，size 必须在1到100之间");
        return repository.page(page, size);
    }
}
