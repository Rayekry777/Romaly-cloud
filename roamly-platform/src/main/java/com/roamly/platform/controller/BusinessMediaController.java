package com.roamly.platform.controller;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.result.ErrorResult;
import com.roamly.platform.result.Result;
import com.roamly.platform.security.MerchantAuthorityService;
import com.roamly.platform.service.BusinessMediaService;
import com.roamly.platform.vo.BusinessMediaView;

import com.roamly.api.merchant.MerchantAuthority;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 商户私有经营媒体的上传、临时删除和鉴权读取入口。 */
@RestController
@RequestMapping("/v1/merchant/business-media/images")
@SecurityRequirement(name = "BearerAuth")
@Tag(name = "商户经营媒体")
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class BusinessMediaController {
    private final BusinessMediaService service;

    public BusinessMediaController(BusinessMediaService service) {
        this.service = service;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "上传临时经营图片", operationId = "BusinessMediaController_upload")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "上传成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "413", description = "图片超过10MB", content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "对象存储或商户认证不可用", content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ResponseEntity<Result<BusinessMediaView>> upload(
            @RequestAttribute(MerchantAuthorityService.ATTRIBUTE) MerchantAuthority authority,
            @Parameter(description = "图片文件", required = true) @RequestParam("file") MultipartFile file,
            @Parameter(description = "LICENSE、GALLERY、VOUCHER_COVER、VOUCHER_DETAIL或MERCHANT_AVATAR", required = true)
                    @RequestParam("purpose") String purpose) {
        return ResponseEntity.status(HttpStatus.CREATED).body(Result.ok(service.upload(authority, file, purpose)));
    }

    @DeleteMapping("/{mediaId}")
    @Operation(summary = "删除临时经营图片", operationId = "BusinessMediaController_delete")
    @ApiResponse(responseCode = "204", description = "删除成功")
    public ResponseEntity<Void> delete(
            @RequestAttribute(MerchantAuthorityService.ATTRIBUTE) MerchantAuthority authority,
            @PathVariable String mediaId) {
        service.deleteTemporary(authority, parseId(mediaId));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{mediaId}/content")
    @Operation(summary = "鉴权读取私有经营图片", operationId = "BusinessMediaController_content")
    public ResponseEntity<byte[]> content(
            @RequestAttribute(MerchantAuthorityService.ATTRIBUTE) MerchantAuthority authority,
            @PathVariable String mediaId) {
        var value = service.read(authority, parseId(mediaId));
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(value.filename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(value.mimeType()))
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(value.content());
    }

    private Long parseId(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw BusinessException.badRequest("INVALID_ID", "mediaId必须是正整数字符串");
        }
    }
}
