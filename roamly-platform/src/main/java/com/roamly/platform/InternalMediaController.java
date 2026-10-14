package com.roamly.platform;

import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 仅供merchant编排调用的申请媒体权威命令与查询。 */
@RestController
@Tag(name = "内部申请媒体")
@SecurityRequirement(name = "ServiceIdentity")
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class InternalMediaController {
    private final BusinessMediaService service;

    public InternalMediaController(BusinessMediaService service) {
        this.service = service;
    }

    @PostMapping(value = InternalMediaFilter.RENEW_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_validateAndRenewApplication",
            summary = "幂等校验并续租入驻草稿媒体")
    public ApplicationMediaSnapshot validateAndRenew(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ApplicationMediaCommand command) {
        return service.validateAndRenewApplication(caller, idempotencyKey, command);
    }

    @PostMapping(value = InternalMediaFilter.BIND_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_bindApplication",
            summary = "幂等绑定入驻申请媒体")
    public ApplicationMediaSnapshot bind(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ApplicationMediaCommand command) {
        return service.bindApplication(caller, idempotencyKey, command);
    }

    @PostMapping(value = InternalMediaFilter.SNAPSHOT_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_applicationSnapshot",
            summary = "查询入驻申请媒体权威快照")
    public ApplicationMediaSnapshot snapshot(@Valid @RequestBody ApplicationMediaCommand command) {
        return service.applicationSnapshot(command);
    }

    /** 返回申请归属校验后的私有媒体字节和权威响应元数据。 */
    @GetMapping(InternalMediaFilter.CONTENT_PATH)
    @Operation(operationId = "InternalMediaController_applicationContent",
            summary = "读取入驻申请已绑定私有媒体")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "读取成功", content = @Content(mediaType = "image/*")),
        @ApiResponse(responseCode = "404", description = "媒体不存在"),
        @ApiResponse(responseCode = "503", description = "对象存储不可用")
    })
    public ResponseEntity<byte[]> content(@PathVariable String applicationId, @PathVariable String mediaId) {
        BusinessMediaService.BusinessMediaContent content =
                service.readApplicationContent(applicationId, mediaId);
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(content.filename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.mimeType()))
                .contentLength(content.content().length)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(content.content());
    }
}
