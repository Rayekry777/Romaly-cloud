package com.roamly.identity;

import com.ray.result.ErrorResult;
import com.roamly.api.identity.AdminAuthority;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/** 独立服务身份与管理员会话共同保护的内部只读授权入口。 */
@Slf4j
@Validated
@RestController
@RequestMapping("/internal/v1/admins")
@Tag(name = "内部管理员身份")
public class InternalAdminController {
    private final InternalAdminService service;
    public InternalAdminController(InternalAdminService service) { this.service = service; }

    /** 权限参数必须进入服务签名；调用方不能用外部Bearer替代服务身份。 */
    @GetMapping("/session")
    @Operation(summary = "校验管理员当前会话与权限", operationId = "verifyAdminAuthority")
    @SecurityRequirement(name = "ServiceIdentity")
    @SecurityRequirement(name = "BearerAuth")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "权威授权摘要", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "权限参数缺失或格式无效", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "服务身份、管理员会话或账号状态无效", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "服务能力范围不足、管理员权限不足或必须先改密", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "服务身份校验依赖不可用", content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResult.class)))})
    public AdminAuthority session(
            @Parameter(description = "目标业务要求的权限，纳入服务签名", required = true, example = "AUDIT_READ")
            @RequestParam @NotBlank @Pattern(regexp = "[A-Z][A-Z_]{0,63}") String permission) {
        log.debug("[内部身份] 校验管理员当前权限");
        return service.session(permission);
    }
}
