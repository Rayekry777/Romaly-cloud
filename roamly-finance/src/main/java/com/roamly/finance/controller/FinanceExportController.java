package com.roamly.finance.controller;

import com.roamly.finance.result.FinanceErrorResult;
import com.roamly.finance.service.FinanceAdminExportService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理端finance自有资源的同步XLSX导出入口。 */
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "结算与导出")
public class FinanceExportController {
    private static final MediaType XLSX = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private final FinanceAdminExportService exports;

    public FinanceExportController(FinanceAdminExportService exports) { this.exports = exports; }

    @PostMapping("/v1/admin/{resource}/export")
    @Operation(summary = "导出管理数据", operationId = "exportAdminResource")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "XLSX文件",
                content = @Content(mediaType =
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        schema = @Schema(type = "string", format = "binary"))),
        @ApiResponse(responseCode = "400", description = "资源不支持或超过10000行",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "管理员缺少对应资源权限",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = FinanceErrorResult.class)))
    })
    public ResponseEntity<byte[]> export(@PathVariable String resource) {
        var file = exports.export(resource);
        return ResponseEntity.ok().contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=" + file.fileName())
                .body(file.content());
    }
}
