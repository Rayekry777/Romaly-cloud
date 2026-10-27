package com.roamly.support;

import com.ray.result.PageResult;
import com.ray.result.Result;
import com.ray.vo.CustomerServiceTicketVO;
import com.ray.vo.CustomerServiceMessagePageVO;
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

/** 消费者只访问本人主动创建的客服工单。 */
@Validated
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "客服工单")
public class SupportTicketController {
    private final SupportTicketService service;

    public SupportTicketController(SupportTicketService service) {
        this.service = service;
    }

    /** 查询当前消费者的工单列表。 */
    @GetMapping("/v1/users/me/customer-service/tickets")
    @Operation(summary = "查询我的消费者客服工单",
            operationId = "listMyCustomerServiceTickets")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功"),
        @ApiResponse(responseCode = "400", description = "分页参数错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<PageResult<CustomerServiceTicketVO>> list(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return Result.ok(service.listForConsumer(page, size));
    }

    /** 查询当前消费者拥有的工单详情。 */
    @GetMapping("/v1/users/me/customer-service/tickets/{id}")
    @Operation(summary = "查询消费者客服工单详情",
            operationId = "getMyCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功"),
        @ApiResponse(responseCode = "400", description = "工单ID格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在或不属于当前消费者",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> get(
            @Parameter(description = "客服工单字符串ID", required = true)
            @PathVariable String id) {
        return Result.ok(service.getForConsumer(SupportIds.parse(id, "id")));
    }

    /** 游标查询当前消费者拥有工单的公开消息。 */
    @GetMapping("/v1/users/me/customer-service/tickets/{id}/messages")
    @Operation(summary = "游标查询消费者客服消息",
            operationId = "listMyCustomerServiceMessages")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功并推进已读游标"),
        @ApiResponse(responseCode = "400", description = "ID、游标或条数错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在或不属于当前消费者",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceMessagePageVO> messages(
            @PathVariable String id,
            @Parameter(description = "加载此消息之前的历史消息")
            @RequestParam(name = "before_message_id", required = false) String before,
            @Parameter(description = "加载此消息之后的新消息")
            @RequestParam(name = "after_message_id", required = false) String after,
            @RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit) {
        return Result.ok(service.messagesForConsumer(
                SupportIds.parse(id, "id"),
                SupportIds.parseNullable(before, "before_message_id"),
                SupportIds.parseNullable(after, "after_message_id"), limit));
    }
}
