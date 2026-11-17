package com.roamly.support.controller;

import com.roamly.support.result.SupportErrorResult;
import com.roamly.support.utils.SupportIds;
import com.roamly.support.service.SupportTicketService;

import com.roamly.support.result.PageResult;
import com.roamly.support.result.Result;
import com.roamly.support.vo.CustomerServiceTicketVO;
import com.roamly.support.vo.CustomerServiceMessagePageVO;
import com.roamly.support.dto.CustomerServiceReplyDTO;
import com.roamly.support.dto.CustomerServiceCreateDTO;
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
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 消费者和商户账号分别访问本人主动创建的客服工单。 */
@Validated
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "客服工单")
public class SupportTicketController {
    private final SupportTicketService service;

    public SupportTicketController(SupportTicketService service) {
        this.service = service;
    }

    /** 创建当前消费者拥有的客服工单。 */
    @PostMapping("/v1/users/me/customer-service/tickets")
    @Operation(summary = "创建消费者客服工单",
            operationId = "createCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "创建成功"),
        @ApiResponse(responseCode = "400", description = "请求、类型、ID或关联链路错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "关联资源不存在或不属于当前消费者",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "附件绑定冲突",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "权威依赖暂不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> create(
            @Valid @RequestBody CustomerServiceCreateDTO request) {
        return Result.ok(service.createForConsumer(request));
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

    /** 追加当前消费者可见的公开回复。 */
    @PostMapping("/v1/users/me/customer-service/tickets/{id}/messages")
    @Operation(summary = "回复消费者客服工单",
            operationId = "replyMyCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "回复成功"),
        @ApiResponse(responseCode = "400", description = "请求、消息类型或附件ID错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在或不属于当前消费者",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "工单状态或附件绑定冲突",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> reply(
            @PathVariable String id, @Valid @RequestBody CustomerServiceReplyDTO request) {
        return Result.ok(service.replyForConsumer(SupportIds.parse(id, "id"), request));
    }

    /** 关闭当前消费者拥有且状态允许关闭的工单。 */
    @PostMapping("/v1/users/me/customer-service/tickets/{id}/closure")
    @Operation(summary = "关闭消费者客服工单",
            operationId = "closeMyCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "关闭成功并建立七天重开窗口"),
        @ApiResponse(responseCode = "400", description = "工单ID或数据库状态错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在或不属于当前消费者",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "当前状态不允许关闭",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> close(
            @Parameter(description = "客服工单字符串ID", required = true)
            @PathVariable String id) {
        return Result.ok(service.closeForConsumer(SupportIds.parse(id, "id")));
    }

    /** 在单体一致的状态与时间窗口内重新打开当前消费者工单。 */
    @PostMapping("/v1/users/me/customer-service/tickets/{id}/reopening")
    @Operation(summary = "重新打开消费者客服工单",
            operationId = "reopenMyCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "重新打开成功"),
        @ApiResponse(responseCode = "400", description = "工单ID或数据库状态错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在或不属于当前消费者",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "工单不可重开或重开期限已过",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "消费者认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> reopen(
            @Parameter(description = "客服工单字符串ID", required = true)
            @PathVariable String id) {
        return Result.ok(service.reopenForConsumer(SupportIds.parse(id, "id")));
    }

    /** 查询当前商户账号主动创建的平台客服工单。 */
    @GetMapping("/v1/merchant/customer-service/tickets")
    @Operation(summary = "查询当前商户账号的客服工单",
            operationId = "listMerchantCustomerServiceTickets")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功"),
        @ApiResponse(responseCode = "400", description = "分页参数错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号尚未激活",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "商户账号绑定的门店不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<PageResult<CustomerServiceTicketVO>> merchantList(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return Result.ok(service.listForMerchant(page, size));
    }

    /** 查询当前商户账号主动创建的平台客服工单详情。 */
    @GetMapping("/v1/merchant/customer-service/tickets/{id}")
    @Operation(summary = "查询商户客服工单详情",
            operationId = "getMerchantCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功"),
        @ApiResponse(responseCode = "400", description = "工单ID格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号尚未激活",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在或不属于当前商户账号",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "商户账号绑定的门店不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> merchantGet(
            @Parameter(description = "客服工单字符串ID", required = true)
            @PathVariable String id) {
        return Result.ok(service.getForMerchant(SupportIds.parse(id, "id")));
    }

    /** 创建当前商户账号拥有且绑定权威门店的客服工单。 */
    @PostMapping("/v1/merchant/customer-service/tickets")
    @Operation(summary = "商户创建平台客服工单",
            operationId = "createMerchantCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "创建成功"),
        @ApiResponse(responseCode = "400", description = "请求、类型、ID或关联链路错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号尚未激活",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "关联资源不存在或不属于当前门店",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "门店或附件绑定冲突",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "权威依赖暂不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> merchantCreate(
            @Valid @RequestBody CustomerServiceCreateDTO request) {
        return Result.ok(service.createForMerchant(request));
    }

    /** 游标查询当前商户账号拥有工单的公开消息。 */
    @GetMapping("/v1/merchant/customer-service/tickets/{id}/messages")
    @Operation(summary = "游标查询商户客服消息",
            operationId = "listMerchantCustomerServiceMessages")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功并推进已读游标"),
        @ApiResponse(responseCode = "400", description = "ID、游标或条数错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号尚未激活",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在或不属于当前商户账号",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "商户账号绑定的门店不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceMessagePageVO> merchantMessages(
            @PathVariable String id,
            @Parameter(description = "加载此消息之前的历史消息")
            @RequestParam(name = "before_message_id", required = false) String before,
            @Parameter(description = "加载此消息之后的新消息")
            @RequestParam(name = "after_message_id", required = false) String after,
            @RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit) {
        return Result.ok(service.messagesForMerchant(
                SupportIds.parse(id, "id"),
                SupportIds.parseNullable(before, "before_message_id"),
                SupportIds.parseNullable(after, "after_message_id"), limit));
    }

    /** 追加当前商户账号可见的公开回复。 */
    @PostMapping("/v1/merchant/customer-service/tickets/{id}/messages")
    @Operation(summary = "回复商户客服工单",
            operationId = "replyMerchantCustomerServiceTicket")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "回复成功"),
        @ApiResponse(responseCode = "400", description = "请求、消息类型或附件ID错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号尚未激活",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在或不属于当前商户账号",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "工单状态、门店或附件绑定冲突",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "商户认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceTicketVO> merchantReply(
            @PathVariable String id,
            @Valid @RequestBody CustomerServiceReplyDTO request) {
        return Result.ok(service.replyForMerchant(SupportIds.parse(id, "id"), request));
    }
}
