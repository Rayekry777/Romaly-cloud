package com.roamly.support.controller;

import com.roamly.support.result.SupportErrorResult;
import com.roamly.support.service.SupportAttachmentService;
import com.roamly.support.utils.SupportIds;

import com.roamly.support.result.Result;
import com.roamly.support.vo.CustomerServiceAttachmentVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 三个登录域分别访问其受权客服工单内的私有图片附件。 */
@RestController
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "客服附件")
public class SupportAttachmentController {
    private final SupportAttachmentService service;

    public SupportAttachmentController(SupportAttachmentService service) {
        this.service = service;
    }

    /** 上传当前消费者工单的临时图片。 */
    @PostMapping(value = "/v1/users/me/customer-service/tickets/{ticketId}/attachments",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "消费者上传客服附件",
            operationId = "uploadMyCustomerServiceAttachment")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "上传成功"),
        @ApiResponse(responseCode = "400", description = "ID或图片格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在或不属于当前消费者",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "413", description = "图片超过10MB",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "认证或对象存储不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceAttachmentVO> consumerUpload(
            @PathVariable String ticketId, @RequestParam("file") MultipartFile file) {
        return Result.ok(service.upload(SupportIds.parse(ticketId, "ticketId"), file,
                SupportAttachmentService.Actor.CONSUMER));
    }

    /** 读取当前消费者工单内可见的私有附件。 */
    @GetMapping("/v1/users/me/customer-service/tickets/{ticketId}/attachments/{attachmentId}/content")
    @Operation(summary = "消费者读取客服附件",
            operationId = "getMyCustomerServiceAttachmentContent")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "读取成功"),
        @ApiResponse(responseCode = "400", description = "ID格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单或附件不存在、不可见",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "认证或对象存储不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public ResponseEntity<byte[]> consumerContent(
            @PathVariable String ticketId, @PathVariable String attachmentId) {
        return content(service.read(SupportIds.parse(ticketId, "ticketId"),
                SupportIds.parse(attachmentId, "attachmentId"),
                SupportAttachmentService.Actor.CONSUMER));
    }

    /** 删除当前消费者本人上传且尚未绑定的临时附件。 */
    @DeleteMapping("/v1/users/me/customer-service/tickets/{ticketId}/attachments/{attachmentId}")
    @Operation(summary = "消费者删除临时客服附件",
            operationId = "deleteMyCustomerServiceAttachment")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "删除成功"),
        @ApiResponse(responseCode = "400", description = "ID格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单或附件不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "附件已绑定或无权删除",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public ResponseEntity<Void> consumerDelete(
            @PathVariable String ticketId, @PathVariable String attachmentId) {
        service.deleteTemporary(SupportIds.parse(ticketId, "ticketId"),
                SupportIds.parse(attachmentId, "attachmentId"),
                SupportAttachmentService.Actor.CONSUMER);
        return ResponseEntity.noContent().build();
    }

    /** 上传当前商户账号工单的临时图片。 */
    @PostMapping(value = "/v1/merchant/customer-service/tickets/{ticketId}/attachments",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "商户上传客服附件",
            operationId = "uploadMerchantCustomerServiceAttachment")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "上传成功"),
        @ApiResponse(responseCode = "400", description = "ID或图片格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号或门店不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在或不属于当前商户账号",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "413", description = "图片超过10MB",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "认证或对象存储不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceAttachmentVO> merchantUpload(
            @PathVariable String ticketId, @RequestParam("file") MultipartFile file) {
        return Result.ok(service.upload(SupportIds.parse(ticketId, "ticketId"), file,
                SupportAttachmentService.Actor.MERCHANT));
    }

    /** 读取当前商户账号工单内可见的私有附件。 */
    @GetMapping("/v1/merchant/customer-service/tickets/{ticketId}/attachments/{attachmentId}/content")
    @Operation(summary = "商户读取客服附件",
            operationId = "getMerchantCustomerServiceAttachmentContent")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "读取成功"),
        @ApiResponse(responseCode = "400", description = "ID格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号或门店不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单或附件不存在、不可见",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "认证或对象存储不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public ResponseEntity<byte[]> merchantContent(
            @PathVariable String ticketId, @PathVariable String attachmentId) {
        return content(service.read(SupportIds.parse(ticketId, "ticketId"),
                SupportIds.parse(attachmentId, "attachmentId"),
                SupportAttachmentService.Actor.MERCHANT));
    }

    /** 删除当前商户账号本人上传且尚未绑定的临时附件。 */
    @DeleteMapping("/v1/merchant/customer-service/tickets/{ticketId}/attachments/{attachmentId}")
    @Operation(summary = "商户删除临时客服附件",
            operationId = "deleteMerchantCustomerServiceAttachment")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "删除成功"),
        @ApiResponse(responseCode = "400", description = "ID格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "商户登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "商户账号或门店不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单或附件不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "附件已绑定或无权删除",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public ResponseEntity<Void> merchantDelete(
            @Parameter(description = "客服工单字符串ID") @PathVariable String ticketId,
            @Parameter(description = "客服附件字符串ID") @PathVariable String attachmentId) {
        service.deleteTemporary(SupportIds.parse(ticketId, "ticketId"),
                SupportIds.parse(attachmentId, "attachmentId"),
                SupportAttachmentService.Actor.MERCHANT);
        return ResponseEntity.noContent().build();
    }

    /** 为管理员可读的工单上传当前管理员拥有的临时图片。 */
    @PostMapping(value = "/v1/admin/customer-service/tickets/{ticketId}/attachments",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "客服上传工单附件",
            operationId = "uploadAdminCustomerServiceAttachment")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "上传成功"),
        @ApiResponse(responseCode = "400", description = "ID或图片格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服读取权限",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "413", description = "图片超过10MB",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "认证或对象存储不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public Result<CustomerServiceAttachmentVO> adminUpload(
            @PathVariable String ticketId, @RequestParam("file") MultipartFile file) {
        return Result.ok(service.upload(SupportIds.parse(ticketId, "ticketId"), file,
                SupportAttachmentService.Actor.ADMIN));
    }

    /** 管理员可读取工单内的公开或内部附件。 */
    @GetMapping("/v1/admin/customer-service/tickets/{ticketId}/attachments/{attachmentId}/content")
    @Operation(summary = "客服读取工单附件",
            operationId = "getAdminCustomerServiceAttachmentContent")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "读取成功"),
        @ApiResponse(responseCode = "400", description = "ID格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服读取权限",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单或附件不存在、临时附件不属于本人",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "认证或对象存储不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public ResponseEntity<byte[]> adminContent(
            @PathVariable String ticketId, @PathVariable String attachmentId) {
        return content(service.read(SupportIds.parse(ticketId, "ticketId"),
                SupportIds.parse(attachmentId, "attachmentId"),
                SupportAttachmentService.Actor.ADMIN));
    }

    /** 管理员只能删除本人上传且尚未绑定的临时附件。 */
    @DeleteMapping("/v1/admin/customer-service/tickets/{ticketId}/attachments/{attachmentId}")
    @Operation(summary = "客服删除临时附件",
            operationId = "deleteAdminCustomerServiceAttachment")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "删除成功"),
        @ApiResponse(responseCode = "400", description = "ID格式错误",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "管理员登录无效或已过期",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "403", description = "缺少客服读取权限",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "工单或附件不存在",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "409", description = "附件已绑定或不属于当前管理员",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "管理员认证服务不可用",
                content = @Content(schema = @Schema(implementation = SupportErrorResult.class)))
    })
    public ResponseEntity<Void> adminDelete(
            @PathVariable String ticketId, @PathVariable String attachmentId) {
        service.deleteTemporary(SupportIds.parse(ticketId, "ticketId"),
                SupportIds.parse(attachmentId, "attachmentId"),
                SupportAttachmentService.Actor.ADMIN);
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<byte[]> content(SupportAttachmentService.AttachmentContent content) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(content.mimeType()))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                        .filename(content.filename(), StandardCharsets.UTF_8).build().toString())
                .body(content.content());
    }
}
