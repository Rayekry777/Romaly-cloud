package com.roamly.platform.controller;

import com.roamly.platform.result.PageResult;
import com.roamly.platform.result.Result;
import com.roamly.platform.security.AdminAuthorityService;
import com.roamly.platform.service.AdminAuditQueryService;
import com.roamly.platform.vo.AdminAuditLogVO;

import com.roamly.api.identity.AdminAuthority;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

/** 与单体相同的管理员审计查询入口，权限与数据访问由本服务执行。 */
@Slf4j
@RestController
@RequestMapping("/v1/admin/audit-logs")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "操作审计")
public class AdminAuditController {
    private final AdminAuditQueryService service;
    public AdminAuditController(AdminAuditQueryService service) { this.service = service; }

    /** 返回所有操作者类型的审计事实，沿用原页码和排序语义。 */
    @GetMapping
    @Operation(summary = "查询操作审计", operationId = "AdminAuditController_list")
    public Result<PageResult<AdminAuditLogVO>> list(@RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size, HttpServletRequest request) {
        log.debug("[操作审计] 分页查询，page={}，size={}", page, size);
        return Result.ok(service.list((AdminAuthority) request.getAttribute(AdminAuthorityService.ATTRIBUTE), page, size));
    }
}
