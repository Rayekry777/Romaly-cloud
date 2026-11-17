package com.roamly.support.controller;

import com.roamly.support.result.SupportErrorResult;
import com.roamly.support.service.SupportAdminQueryService;
import com.roamly.support.utils.SupportIds;

import com.roamly.support.result.PageResult;
import com.roamly.support.result.Result;
import com.roamly.support.vo.CustomerServiceMessagePageVO;
import com.roamly.support.vo.CustomerServiceTicketVO;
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
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 管理端客服队列、详情和消息只读入口。 */
@Validated
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "管理端客服")
public class SupportAdminQueryController {
    private final SupportAdminQueryService service;

    public SupportAdminQueryController(SupportAdminQueryService service) {
        this.service = service;
    }

    /** 查询全部或固定工作队列中的客服工单。 */
    @GetMapping("/v1/admin/customer-service/tickets")
    @Operation(summary = "查询客服队列",
            operationId = "listAdminCustomerServiceTickets")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功"),
        @ApiResponse(responseCode = "400", description = "筛选、标签或分页参数错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服读取权限或必须修改密码",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<PageResult<CustomerServiceTicketVO>> list(
            @Parameter(description = "ALL、UNCLAIMED、MINE、SLA_BREACHED、HIGH_PRIORITY或REFUND")
            @RequestParam(required = false) String queue,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String applicantType,
            @RequestParam(required = false) String tagId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return Result.ok(service.list(queue, status, applicantType,
                SupportIds.parseNullable(tagId, "tagId"), page, size));
    }

    /** 查询包含内部备注与最近消息的客服工单详情。 */
    @GetMapping("/v1/admin/customer-service/tickets/{id}")
    @Operation(summary = "查询客服工单",
            operationId = "getAdminCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功"),
        @ApiResponse(responseCode = "400", description = "工单ID格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服读取权限或必须修改密码",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "客服工单不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> get(@PathVariable String id) {
        return Result.ok(service.get(SupportIds.parse(id, "id")));
    }

    /** 游标读取公开、内部和系统消息，并推进管理员独立已读位置。 */
    @GetMapping("/v1/admin/customer-service/tickets/{id}/messages")
    @Operation(summary = "游标查询客服消息",
            operationId = "listAdminCustomerServiceMessages")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功并推进管理员已读游标"),
        @ApiResponse(responseCode = "400", description = "ID、游标或条数错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服读取权限或必须修改密码",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "客服工单不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceMessagePageVO> messages(
            @PathVariable String id,
            @RequestParam(name = "before_message_id", required = false) String before,
            @RequestParam(name = "after_message_id", required = false) String after,
            @RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit) {
        return Result.ok(service.messages(SupportIds.parse(id, "id"),
                SupportIds.parseNullable(before, "before_message_id"),
                SupportIds.parseNullable(after, "after_message_id"), limit));
    }
}
