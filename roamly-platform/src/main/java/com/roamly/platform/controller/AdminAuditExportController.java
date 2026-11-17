package com.roamly.platform.controller;

import com.roamly.platform.result.ErrorResult;
import com.roamly.platform.service.AdminAuditExportService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理端platform自有审计事实的同步XLSX导出入口。 */
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "操作审计")
public class AdminAuditExportController {
    private static final MediaType XLSX = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private final AdminAuditExportService exports;

    public AdminAuditExportController(AdminAuditExportService exports) {
        this.exports = exports;
    }

    /** 导出审计事实；非platform资源在鉴权前稳定拒绝。 */
    @PostMapping("/v1/admin/{resource}/export")
    @Operation(summary = "导出操作审计", operationId = "exportAdminResource")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "XLSX文件",
                content = @Content(mediaType =
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        schema = @Schema(type = "string", format = "binary"))),
        @ApiResponse(responseCode = "400", description = "资源不支持或超过10000行",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员缺少审计读取权限",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ResponseEntity<byte[]> export(@PathVariable String resource,
            HttpServletRequest request) {
        var file = exports.export(resource, request);
        return ResponseEntity.ok().contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=" + file.fileName())
                .body(file.content());
    }
}
