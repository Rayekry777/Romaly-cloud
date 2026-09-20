package com.ray.controller;

import com.ray.enums.AdminRole;
import com.ray.enums.AdminStatus;
import com.ray.result.ErrorResult;
import com.ray.result.PageResult;
import com.ray.result.Result;
import com.ray.service.AdminUserQueryService;
import com.ray.vo.AdminUserVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/** 管理员账号只读治理入口，写治理待审计与实时能力完成后接入。 */
@Slf4j
@Validated
@RestController
@RequestMapping("/v1/admin/users")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "管理员账号")
@ApiResponses({
    @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
    @ApiResponse(responseCode = "400", description = "参数校验失败",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "401", description = "管理员会话无效或账号已停用",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "403", description = "缺少治理权限或必须先改密",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class))),
    @ApiResponse(responseCode = "500", description = "服务器内部错误",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class)))})
public class AdminUserController {
    private final AdminUserQueryService service;
    public AdminUserController(AdminUserQueryService service) { this.service = service; }

    /** 分页查询管理员账号，原LIKE通配规则与ID排序保持不变。 */
    @GetMapping
    @Operation(summary = "分页查询管理员", operationId = "listAdminUsers")
    public Result<PageResult<AdminUserVO>> list(
            @Parameter(description = "用户名或显示名关键字") @RequestParam(required = false) String keyword,
            @Parameter(description = "固定角色") @RequestParam(required = false) AdminRole role,
            @Parameter(description = "账号状态") @RequestParam(required = false) AdminStatus status,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        log.debug("[管理员治理] 分页查询，page={}，size={}", page, size);
        return Result.ok(service.list(keyword, role, status, page, size));
    }

    /** 查询目标管理员资料，不返回凭据。 */
    @GetMapping("/{adminUserId}")
    @Operation(summary = "查询管理员详情", operationId = "getAdminUser")
    @ApiResponse(responseCode = "404", description = "管理员账号不存在",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class)))
    public Result<AdminUserVO> get(@Parameter(description = "管理员ID，正整数字符串") @PathVariable String adminUserId) {
        log.debug("[管理员治理] 查询账号详情");
        return Result.ok(service.get(adminUserId));
    }
}
