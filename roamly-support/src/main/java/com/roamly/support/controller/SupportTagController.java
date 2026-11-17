package com.roamly.support.controller;

import com.roamly.support.result.SupportErrorResult;
import com.roamly.support.utils.SupportIds;
import com.roamly.support.service.SupportTagService;

import com.roamly.support.dto.CustomerServiceTagUpdateDTO;
import com.roamly.support.result.Result;
import com.roamly.support.vo.CustomerServiceTagVO;
import com.roamly.support.vo.CustomerServiceTicketVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 单体兼容的管理端客服标签字典与工单标签入口。 */
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "管理端客服")
public class SupportTagController {
    private final SupportTagService service;

    public SupportTagController(SupportTagService service) {
        this.service = service;
    }

    /** 查询当前启用的标签字典。 */
    @GetMapping("/v1/admin/customer-service/tags")
    @Operation(summary = "查询客服标签", operationId = "listCustomerServiceTags")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功"),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服读取权限",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<List<CustomerServiceTagVO>> tags() {
        return Result.ok(service.tags());
    }

    /** 原子替换工单的完整标签集合。 */
    @PutMapping("/v1/admin/customer-service/tickets/{id}/tags")
    @Operation(summary = "替换工单标签", operationId = "replaceCustomerServiceTicketTags")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "替换成功"),
        @ApiResponse(responseCode = "400", description = "ID或标签集合无效",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服治理权限",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> replace(@PathVariable String id,
            @Valid @RequestBody CustomerServiceTagUpdateDTO request) {
        return Result.ok(service.replace(SupportIds.parse(id, "id"), request));
    }
}
