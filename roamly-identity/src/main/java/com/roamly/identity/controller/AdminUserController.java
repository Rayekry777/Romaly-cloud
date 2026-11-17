package com.roamly.identity.controller;

import com.roamly.identity.enums.AdminRole;
import com.roamly.identity.enums.AdminStatus;
import com.roamly.identity.result.ErrorResult;
import com.roamly.identity.result.PageResult;
import com.roamly.identity.result.Result;
import com.roamly.identity.service.AdminUserQueryService;
import com.roamly.identity.service.AdminUserGovernanceService;
import com.roamly.identity.dto.AdminPasswordResetDTO;
import com.roamly.identity.dto.AdminUserCreateDTO;
import com.roamly.identity.dto.AdminUserUpdateDTO;
import com.roamly.identity.dto.AdminUserVersionDTO;
import com.roamly.identity.vo.AdminUserVO;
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
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 管理员账号治理入口，保留单体权限、版本和错误语义。 */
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
    private final AdminUserGovernanceService governance;
    public AdminUserController(AdminUserQueryService service, AdminUserGovernanceService governance) {
        this.service = service;
        this.governance = governance;
    }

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

    /** 创建管理员账号，创建后必须首次改密。 */
    @PostMapping
    @Operation(summary = "创建管理员", operationId = "createAdminUser")
    @ApiResponse(responseCode = "201", description = "创建成功", useReturnTypeSchema = true)
    public ResponseEntity<Result<AdminUserVO>> create(@jakarta.validation.Valid @RequestBody AdminUserCreateDTO request) {
        return ResponseEntity.status(org.springframework.http.HttpStatus.CREATED).body(Result.ok(governance.create(request)));
    }

    /** 修改管理员显示名和角色。 */
    @PutMapping("/{adminUserId}")
    @Operation(summary = "编辑管理员", operationId = "updateAdminUser")
    public Result<AdminUserVO> update(@PathVariable String adminUserId,
            @jakarta.validation.Valid @RequestBody AdminUserUpdateDTO request) {
        return Result.ok(governance.update(adminUserId, request));
    }

    /** 启用管理员账号。 */
    @PostMapping("/{adminUserId}/activation")
    @Operation(summary = "启用管理员", operationId = "activateAdminUser")
    @ApiResponse(responseCode = "204", description = "启用成功")
    public ResponseEntity<Void> activate(@PathVariable String adminUserId,
            @jakarta.validation.Valid @RequestBody AdminUserVersionDTO request) {
        governance.activate(adminUserId, request);
        return ResponseEntity.noContent().build();
    }

    /** 停用管理员账号。 */
    @PostMapping("/{adminUserId}/disablement")
    @Operation(summary = "停用管理员", operationId = "disableAdminUser")
    @ApiResponse(responseCode = "204", description = "停用成功")
    public ResponseEntity<Void> disable(@PathVariable String adminUserId,
            @jakarta.validation.Valid @RequestBody AdminUserVersionDTO request) {
        governance.disable(adminUserId, request);
        return ResponseEntity.noContent().build();
    }

    /** 重置管理员密码并要求首次改密。 */
    @PostMapping("/{adminUserId}/password-reset")
    @Operation(summary = "重置管理员密码", operationId = "resetAdminUserPassword")
    @ApiResponse(responseCode = "204", description = "密码重置成功")
    public ResponseEntity<Void> resetPassword(@PathVariable String adminUserId,
            @jakarta.validation.Valid @RequestBody AdminPasswordResetDTO request) {
        governance.resetPassword(adminUserId, request);
        return ResponseEntity.noContent().build();
    }
}
