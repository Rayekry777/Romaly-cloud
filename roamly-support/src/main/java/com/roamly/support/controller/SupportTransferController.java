package com.roamly.support.controller;

import com.roamly.support.result.SupportErrorResult;
import com.roamly.support.utils.SupportIds;
import com.roamly.support.service.SupportTransferService;

import com.roamly.support.dto.CustomerServiceTransferDTO;
import com.roamly.support.result.Result;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.support.vo.CustomerServiceTransferVO;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 单体兼容的管理端工单转交与历史入口。 */
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "管理端客服")
public class SupportTransferController {
    private final SupportTransferService service;

    public SupportTransferController(SupportTransferService service) {
        this.service = service;
    }

    /** 转交给当前启用的客服或平台管理员。 */
    @PostMapping("/v1/admin/customer-service/tickets/{id}/transfer")
    @Operation(summary = "转交客服工单", operationId = "transferCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "转交成功"),
        @ApiResponse(responseCode = "400", description = "ID、目标管理员或原因无效",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少治理权限或非当前处理人",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "工单状态或目标受理人冲突",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> transfer(@PathVariable String id,
            @Valid @RequestBody CustomerServiceTransferDTO request) {
        return Result.ok(service.transfer(SupportIds.parse(id, "id"), request));
    }

    /** 查询不可覆盖的工单转交历史。 */
    @GetMapping("/v1/admin/customer-service/tickets/{id}/transfers")
    @Operation(summary = "查询客服转交记录", operationId = "listCustomerServiceTransfers")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功"),
        @ApiResponse(responseCode = "400", description = "工单ID无效",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服读取权限",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<List<CustomerServiceTransferVO>> transfers(
            @PathVariable String id) {
        return Result.ok(service.transfers(SupportIds.parse(id, "id")));
    }
}
