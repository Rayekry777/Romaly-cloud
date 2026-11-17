package com.roamly.platform.controller.internal;

import com.roamly.platform.service.SupportMediaObjectService;

import com.roamly.api.platform.SupportMediaContentSnapshot;
import com.roamly.api.platform.SupportMediaDeleteReceipt;
import com.roamly.api.platform.SupportMediaObjectCommand;
import com.roamly.api.platform.SupportMediaObjectSnapshot;
import com.roamly.api.platform.SupportMediaUploadCommand;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 接收support以独立服务身份发起的客服私有对象操作。 */
@RestController
@RequestMapping("/internal/v1/support-media")
@SecurityRequirement(name = "ServiceIdentity")
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class InternalSupportMediaController {
    private final SupportMediaObjectService service;
    private final HttpServletRequest request;

    public InternalSupportMediaController(
            SupportMediaObjectService service, HttpServletRequest request) {
        this.service = service;
        this.request = request;
    }

    /** 保存已签名的客服私有图片。 */
    @PostMapping("/uploads")
    @Operation(operationId = "uploadSupportMediaObject")
    public SupportMediaObjectSnapshot upload(
            @Valid @RequestBody SupportMediaUploadCommand command) {
        return service.upload(caller(), command);
    }

    /** 读取support已授权的客服私有对象。 */
    @PostMapping("/contents")
    @Operation(operationId = "readSupportMediaObject")
    public SupportMediaContentSnapshot content(
            @Valid @RequestBody SupportMediaObjectCommand command) {
        return service.content(caller(), command);
    }

    /** 删除support已结束生命周期的客服私有对象。 */
    @PostMapping("/deletions")
    @Operation(operationId = "deleteSupportMediaObject")
    public SupportMediaDeleteReceipt delete(
            @Valid @RequestBody SupportMediaObjectCommand command) {
        return service.delete(caller(), command);
    }

    private String caller() {
        Object value = request.getAttribute("roamly.service.caller");
        return value == null ? "" : value.toString();
    }
}
