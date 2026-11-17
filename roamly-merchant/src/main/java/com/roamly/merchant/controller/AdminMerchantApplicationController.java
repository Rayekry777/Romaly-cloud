package com.roamly.merchant.controller;

import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.dto.MerchantApplicationApprovalDTO;
import com.roamly.merchant.dto.MerchantApplicationRejectionDTO;
import com.roamly.merchant.result.ErrorResult;
import com.roamly.merchant.result.PageResult;
import com.roamly.merchant.result.Result;
import com.roamly.merchant.service.AdminMerchantApplicationQueryService;
import com.roamly.merchant.service.AdminMerchantApplicationReviewService;
import com.roamly.merchant.utils.converter.IdUtils;
import com.roamly.merchant.vo.MerchantApplicationReviewDetailVO;
import com.roamly.merchant.vo.MerchantApplicationReviewListItemVO;
import com.roamly.merchant.vo.MerchantApplicationReviewResultVO;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.merchant.security.AdminAuthorityService;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.http.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/** 管理端商户入驻申请查询、私有媒体读取和审核命令接口。 */
@Validated
@RestController
@RequestMapping("/v1/admin/merchant-applications")
@SecurityRequirement(name="BearerAuth")
@Tag(name="管理端商户申请审核")
public class AdminMerchantApplicationController {
    private final AdminMerchantApplicationQueryService service;
    private final AdminMerchantApplicationReviewService reviews;
    private final HttpServletRequest request;
    public AdminMerchantApplicationController(AdminMerchantApplicationQueryService service,
            AdminMerchantApplicationReviewService reviews,HttpServletRequest request) {
        this.service=service;this.reviews=reviews;this.request=request;
    }

    /** 按单体筛选和排序规则分页查询申请。 */
    @GetMapping
    @Operation(summary="分页查询商户申请",operationId="listAdminMerchantApplications")
    @ApiResponses({
        @ApiResponse(responseCode="200",description="查询成功",useReturnTypeSchema=true),
        @ApiResponse(responseCode="403",description="无审核权限",content=@Content(schema=@Schema(implementation=ErrorResult.class)))
    })
    public Result<PageResult<MerchantApplicationReviewListItemVO>> list(
            @RequestParam(required=false) MerchantApplicationStatus status,
            @RequestParam(required=false) String cityCode,
            @Parameter(description="字符串门店类目 ID") @RequestParam(required=false) String shopTypeId,
            @Parameter(description="精确联系人手机号") @RequestParam(required=false) String phone,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime submittedFrom,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE_TIME) LocalDateTime submittedTo,
            @RequestParam(defaultValue="1") @Min(1) int page,
            @RequestParam(defaultValue="20") @Min(1) @Max(100) int size) {
        return Result.ok(service.list(authority(),status,cityCode,parseOptionalId(shopTypeId,"shopTypeId"),
            phone,submittedFrom,submittedTo,page,size));
    }

    /** 查询一条申请的权威媒体、审核记录及敏感资料，并同步记录查看审计。 */
    @GetMapping("/{applicationId}")
    @Operation(summary="查询商户申请审核详情",operationId="getAdminMerchantApplication")
    @ApiResponses({
        @ApiResponse(responseCode="200",description="查询成功",useReturnTypeSchema=true),
        @ApiResponse(responseCode="403",description="无审核权限",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="404",description="申请不存在",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="503",description="权威依赖或审计不可用",content=@Content(schema=@Schema(implementation=ErrorResult.class)))
    })
    public Result<MerchantApplicationReviewDetailVO> get(
            @Parameter(description="字符串商户申请 ID") @PathVariable String applicationId) {
        return Result.ok(service.get(authority(),applicationId));
    }

    /** 读取申请归属校验后的私有图片并保持单体响应头。 */
    @GetMapping("/{applicationId}/media/{mediaId}/content")
    @Operation(summary="读取申请私有经营图片",operationId="getAdminMerchantApplicationMediaContent")
    @ApiResponses({
        @ApiResponse(responseCode="200",description="读取成功",content=@Content(mediaType="image/*")),
        @ApiResponse(responseCode="403",description="无审核权限",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="404",description="申请或媒体不存在",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="503",description="对象存储不可用",content=@Content(schema=@Schema(implementation=ErrorResult.class)))
    })
    public ResponseEntity<byte[]> content(@PathVariable String applicationId,@PathVariable String mediaId) {
        AdminMerchantApplicationQueryService.AdminMediaContent content=
            service.readMedia(authority(),applicationId,mediaId);
        byte[] bytes=content.content();
        ContentDisposition disposition=ContentDisposition.inline()
            .filename(content.filename(),StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(content.mimeType()))
            .contentLength(bytes.length)
            .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate())
            .header(HttpHeaders.CONTENT_DISPOSITION,disposition.toString()).body(bytes);
    }

    /** 幂等审核通过申请并返回已提交的申请和门店结果。 */
    @PostMapping("/{applicationId}/approval")
    @Operation(summary="审核通过商户申请",operationId="approveAdminMerchantApplication")
    @ApiResponses({
        @ApiResponse(responseCode="200",description="审核通过",useReturnTypeSchema=true),
        @ApiResponse(responseCode="403",description="无审核权限",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="404",description="申请不存在",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="409",description="状态、版本或幂等冲突",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="503",description="媒体、审计或管理员摘要不可用",content=@Content(schema=@Schema(implementation=ErrorResult.class)))
    })
    public Result<MerchantApplicationReviewResultVO> approve(@PathVariable String applicationId,
            @Parameter(description="8至128位审核幂等键",required=true)
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp="[A-Za-z0-9._:-]{8,128}",message="Idempotency-Key 格式无效") String idempotencyKey,
            @Valid @RequestBody MerchantApplicationApprovalDTO command) {
        return Result.ok(reviews.approve(authority(),applicationId,idempotencyKey,command));
    }

    /** 幂等驳回申请并返回已提交的审核结果。 */
    @PostMapping("/{applicationId}/rejection")
    @Operation(summary="驳回商户申请",operationId="rejectAdminMerchantApplication")
    @ApiResponses({
        @ApiResponse(responseCode="200",description="审核驳回",useReturnTypeSchema=true),
        @ApiResponse(responseCode="403",description="无审核权限",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="404",description="申请不存在",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="409",description="状态、版本或幂等冲突",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="503",description="审计或管理员摘要不可用",content=@Content(schema=@Schema(implementation=ErrorResult.class)))
    })
    public Result<MerchantApplicationReviewResultVO> reject(@PathVariable String applicationId,
            @Parameter(description="8至128位审核幂等键",required=true)
            @RequestHeader("Idempotency-Key")
            @Pattern(regexp="[A-Za-z0-9._:-]{8,128}",message="Idempotency-Key 格式无效") String idempotencyKey,
            @Valid @RequestBody MerchantApplicationRejectionDTO command) {
        return Result.ok(reviews.reject(authority(),applicationId,idempotencyKey,command));
    }

    private AdminAuthority authority() {
        return (AdminAuthority)request.getAttribute(AdminAuthorityService.ATTRIBUTE);
    }
    private Long parseOptionalId(String value,String field) {
        return StringUtils.hasText(value)?IdUtils.parse(value,field):null;
    }
}
