package com.ray.controller;

import com.ray.dto.PasswordChangeDTO;
import com.ray.dto.PhoneChangeDTO;
import com.ray.dto.PhoneSmsCodeDTO;
import com.ray.result.ErrorResult;
import com.ray.service.UserAccountSecurityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 消费者账号安全入口，保留单体路径、运行时操作标识及无响应体语义。 */
@Slf4j
@RestController
@RequestMapping("/v1/users")
@Tag(name = "用户")
@SecurityRequirement(name = "BearerAuth")
@ApiResponses({
    @ApiResponse(responseCode = "204", description = "操作成功，无响应体"),
    @ApiResponse(responseCode = "404", description = "账号不存在",
        content = @Content(schema = @Schema(implementation = ErrorResult.class)))
})
public class UserController {
    private final UserAccountSecurityService securityService;

    public UserController(UserAccountSecurityService securityService) {
        this.securityService = securityService;
    }

    /** 向未占用的新手机号发送专用于换绑的验证码。 */
    @PostMapping("/me/phone-change/sms-codes")
    @Operation(summary = "发送新手机号换绑验证码", operationId = "sendCurrentUserPhoneChangeCode")
    @ApiResponse(responseCode = "503", description = "当前环境未配置短信供应商",
        content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    public ResponseEntity<Void> sendPhoneChangeCode(@Valid @RequestBody PhoneSmsCodeDTO request) {
        log.debug("[消费者账号] 请求换绑验证码");
        securityService.sendPhoneChangeCode(request);
        return ResponseEntity.noContent().build();
    }

    /** 校验旧密码与新号验证码，提交成功后使全部旧会话失效。 */
    @PutMapping("/me/phone")
    @Operation(summary = "换绑本人手机号", operationId = "changeCurrentUserPhone")
    public ResponseEntity<Void> changePhone(@Valid @RequestBody PhoneChangeDTO request) {
        log.info("[消费者账号] 请求换绑手机号");
        securityService.changePhone(request);
        return ResponseEntity.noContent().build();
    }

    /** 向当前手机号发送专用于改密的验证码。 */
    @PostMapping("/me/password-change/sms-codes")
    @Operation(summary = "发送本人密码修改验证码", operationId = "sendCurrentUserPasswordChangeCode")
    @ApiResponse(responseCode = "503", description = "当前环境未配置短信供应商",
        content = @Content(schema = @Schema(implementation = ErrorResult.class)))
    public ResponseEntity<Void> sendPasswordChangeCode() {
        log.debug("[消费者账号] 请求改密验证码");
        securityService.sendPasswordChangeCode();
        return ResponseEntity.noContent().build();
    }

    /** 修改密码摘要，提交成功后使全部旧会话失效。 */
    @PutMapping("/me/password")
    @Operation(summary = "修改本人密码", operationId = "changeCurrentUserPassword")
    public ResponseEntity<Void> changePassword(@Valid @RequestBody PasswordChangeDTO request) {
        log.info("[消费者账号] 请求修改密码");
        securityService.changePassword(request);
        return ResponseEntity.noContent().build();
    }
}
