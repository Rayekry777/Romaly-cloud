package com.roamly.identity.controller;

import com.roamly.identity.dto.AdminLoginDTO;
import com.roamly.identity.dto.AdminPasswordChangeDTO;
import com.roamly.identity.result.Result;
import com.roamly.identity.result.ErrorResult;
import com.roamly.identity.service.AdminAuthService;
import com.roamly.identity.vo.AdminAuthTokenVO;
import com.roamly.identity.vo.CurrentAdminVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 管理端登录、会话查询、改密和注销入口。 */
@RestController
@RequestMapping("/v1/admin/auth")
@Tag(name = "管理端认证")
public class AdminAuthController {
    private final AdminAuthService service;
    public AdminAuthController(AdminAuthService service) { this.service = service; }
    /** 管理员登录。 */
    @PostMapping("/login") @SecurityRequirements @Operation(summary = "管理员登录", operationId = "loginAdmin")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "登录成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "401", description = "用户名、密码或账号状态无效",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务暂不可用",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class)))})
    public Result<AdminAuthTokenVO> login(@Valid @RequestBody AdminLoginDTO request, HttpServletRequest servletRequest) { return Result.ok(service.login(request, servletRequest.getRemoteAddr())); }
    /** 查询当前管理员。 */
    @GetMapping("/me") @SecurityRequirement(name = "BearerAuth") @Operation(summary = "查询当前管理员", operationId = "getCurrentAdmin")
    public Result<CurrentAdminVO> me() { return Result.ok(service.currentAdmin()); }
    /** 修改本人密码。 */
    @PutMapping("/password") @SecurityRequirement(name = "BearerAuth") @Operation(summary = "修改管理员本人密码", operationId = "changeAdminPassword") @ApiResponse(responseCode = "204", description = "密码修改成功")
    public ResponseEntity<Void> changePassword(@Valid @RequestBody AdminPasswordChangeDTO request) { service.changePassword(request); return ResponseEntity.noContent().build(); }
    /** 注销当前管理员会话。 */
    @PostMapping("/logout") @SecurityRequirement(name = "BearerAuth") @Operation(summary = "注销管理员当前会话", operationId = "logoutAdmin") @ApiResponse(responseCode = "204", description = "注销成功")
    public ResponseEntity<Void> logout() { service.logout(); return ResponseEntity.noContent().build(); }
}
