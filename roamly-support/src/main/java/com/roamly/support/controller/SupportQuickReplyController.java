package com.roamly.support.controller;

import com.roamly.support.result.SupportErrorResult;
import com.roamly.support.utils.SupportIds;
import com.roamly.support.service.SupportQuickReplyService;

import com.roamly.support.dto.CustomerServiceQuickReplyDTO;
import com.roamly.support.result.Result;
import com.roamly.support.vo.CustomerServiceQuickReplyVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 单体兼容的管理端快捷回复列表、创建和删除入口。 */
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "管理端客服")
public class SupportQuickReplyController {
    private final SupportQuickReplyService service;

    public SupportQuickReplyController(SupportQuickReplyService service) {
        this.service = service;
    }

    @GetMapping("/v1/admin/customer-service/quick-replies")
    @Operation(summary = "查询快捷回复", operationId = "listCustomerServiceQuickReplies")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功"),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服读取权限",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<List<CustomerServiceQuickReplyVO>> list() {
        return Result.ok(service.list());
    }

    @PostMapping("/v1/admin/customer-service/quick-replies")
    @Operation(summary = "创建快捷回复", operationId = "createCustomerServiceQuickReply")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "创建成功"),
        @ApiResponse(responseCode = "400", description = "模板内容或范围无效",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少权限或团队模板角色不符",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceQuickReplyVO> create(
            @Valid @RequestBody CustomerServiceQuickReplyDTO request) {
        return Result.ok(service.create(request));
    }

    @DeleteMapping("/v1/admin/customer-service/quick-replies/{id}")
    @Operation(summary = "删除快捷回复", operationId = "deleteCustomerServiceQuickReply")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "删除成功"),
        @ApiResponse(responseCode = "400", description = "模板ID无效",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少权限或不是模板维护者",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "模板不存在或已删除",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public ResponseEntity<Void> delete(@PathVariable String id) {
        service.delete(SupportIds.parse(id, "id"));
        return ResponseEntity.noContent().build();
    }
}
