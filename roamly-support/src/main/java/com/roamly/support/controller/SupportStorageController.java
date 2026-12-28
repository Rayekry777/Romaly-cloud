package com.roamly.support.controller;

import com.roamly.support.service.AttachmentRecovery;
import com.roamly.support.security.SupportAdminAuthority;
import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.result.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;
import java.util.Map;

/** 客服域只返回附件台账和回收进度，不返回私有地址或消息内容。 */
@RestController
public class SupportStorageController {
    private final SupportAdminAuthority authority;
    private final AttachmentRecovery recovery;
    public SupportStorageController(SupportAdminAuthority authority, AttachmentRecovery recovery) {
        this.authority=authority;
        this.recovery=recovery;
    }

    @GetMapping("/v1/admin/storage/attachments")
    @SecurityRequirement(name="BearerAuth")
    @Operation(summary="客服附件与回收状态",operationId="storageAttachments")
    public Result<List<Map<String,Object>>> attachments() {
        var user=authority.requireRead();
        if (!"PLATFORM_ADMIN".equals(String.valueOf(user.role())) || !user.permissions().contains("STORAGE_READ"))
            throw new SupportBusinessException(403,"ADMIN_FORBIDDEN","无权读取客服附件台账");
        return Result.ok(recovery.inventory());
    }
}
