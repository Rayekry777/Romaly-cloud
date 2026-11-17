package com.roamly.support.controller;

import com.roamly.support.result.SupportErrorResult;
import com.roamly.support.service.SupportAdminCommandService;
import com.roamly.support.utils.SupportIds;

import com.roamly.support.dto.CustomerServiceReplyDTO;
import com.roamly.support.dto.CustomerServiceStatusDTO;
import com.roamly.support.result.Result;
import com.roamly.support.vo.CustomerServiceTicketVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 对齐单体管理端客服工单的认领和回复入口。 */
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "管理端客服")
public class SupportAdminCommandController {
    private final SupportAdminCommandService service;

    public SupportAdminCommandController(SupportAdminCommandService service) {
        this.service = service;
    }

    /** 原子认领一个未分配的开放工单。 */
    @PostMapping("/v1/admin/customer-service/tickets/{id}/claim")
    @Operation(summary = "认领客服工单",
            operationId = "claimCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "认领成功"),
        @ApiResponse(responseCode = "400", description = "工单ID格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服治理权限",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "工单已认领或状态不允许",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> claim(@PathVariable String id) {
        return Result.ok(service.claim(SupportIds.parse(id, "id")));
    }

    /** 公开回复当前工单申请人。 */
    @PostMapping("/v1/admin/customer-service/tickets/{id}/messages")
    @Operation(summary = "回复客服工单",
            operationId = "replyCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "回复成功"),
        @ApiResponse(responseCode = "400", description = "ID、消息或附件参数错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少治理权限或非当前处理人",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "工单状态或附件绑定冲突",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> reply(@PathVariable String id,
            @Valid @RequestBody CustomerServiceReplyDTO request) {
        return Result.ok(service.reply(SupportIds.parse(id, "id"), request));
    }

    /** 写入只对管理员可见的内部备注。 */
    @PostMapping("/v1/admin/customer-service/tickets/{id}/internal-notes")
    @Operation(summary = "添加客服内部备注",
            operationId = "addCustomerServiceInternalNote")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "备注成功"),
        @ApiResponse(responseCode = "400", description = "ID、消息或附件参数错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少治理权限或非当前处理人",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "工单关闭、未认领或附件绑定冲突",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> internalNote(@PathVariable String id,
            @Valid @RequestBody CustomerServiceReplyDTO request) {
        return Result.ok(service.internalNote(SupportIds.parse(id, "id"), request));
    }

    /** 仅允许单体白名单中的人工状态迁移。 */
    @PutMapping("/v1/admin/customer-service/tickets/{id}/status")
    @Operation(summary = "更新客服工单状态",
            operationId = "updateCustomerServiceTicketStatus")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "更新成功"),
        @ApiResponse(responseCode = "400", description = "工单ID或目标状态无效",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少治理权限或非当前处理人",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "当前状态不允许目标迁移",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> updateStatus(@PathVariable String id,
            @Valid @RequestBody CustomerServiceStatusDTO request) {
        return Result.ok(service.updateStatus(SupportIds.parse(id, "id"), request));
    }
}
