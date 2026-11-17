package com.roamly.platform.controller;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.result.ErrorResult;
import com.roamly.platform.result.Result;
import com.roamly.platform.security.ConsumerAuthorityService;
import com.roamly.platform.service.ConsumerMediaService;
import com.roamly.platform.vo.ConsumerMediaView;

import com.roamly.api.identity.ConsumerSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 消费者临时媒体的兼容上传与删除入口。 */
@RestController
@RequestMapping("/v1/media/images")
@Tag(name = "媒体资产")
@SecurityRequirement(name = "BearerAuth")
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class ConsumerMediaController {
    private final ConsumerMediaService service;

    public ConsumerMediaController(ConsumerMediaService service) { this.service = service; }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "上传临时图片", operationId = "MediaAssetController_uploadImage")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "上传成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", description = "图片用途、类型或内容无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "401", description = "消费者会话无效",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "413", description = "图片超过10MB",
                content = @Content(schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "身份或对象存储不可用",
                content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    })
    public ResponseEntity<Result<ConsumerMediaView>> upload(
            @RequestAttribute(ConsumerAuthorityService.ATTRIBUTE) ConsumerSummary consumer,
            @Parameter(description = "JPEG、PNG或WebP图片，最大10MB", required = true)
                    @RequestParam("file") MultipartFile file,
            @Parameter(description = "USER_AVATAR、POST或SHOP_REVIEW", required = true)
                    @RequestParam("purpose") String purpose) {
        return ResponseEntity.status(HttpStatus.CREATED).body(Result.ok(service.upload(consumer, file, purpose)));
    }

    @DeleteMapping("/{mediaId}")
    @Operation(summary = "删除临时图片", operationId = "MediaAssetController_deleteTemporaryImage")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "删除成功"),
        @ApiResponse(responseCode = "400", description = "媒体ID无效"),
        @ApiResponse(responseCode = "401", description = "消费者会话无效"),
        @ApiResponse(responseCode = "403", description = "媒体不属于当前消费者"),
        @ApiResponse(responseCode = "404", description = "媒体不存在"),
        @ApiResponse(responseCode = "409", description = "媒体已绑定")
    })
    public ResponseEntity<Void> delete(
            @RequestAttribute(ConsumerAuthorityService.ATTRIBUTE) ConsumerSummary consumer,
            @PathVariable String mediaId) {
        service.deleteTemporary(consumer, parseId(mediaId));
        return ResponseEntity.noContent().build();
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
