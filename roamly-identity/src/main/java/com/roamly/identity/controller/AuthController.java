package com.roamly.identity.controller;

import com.roamly.identity.result.Result;
import com.roamly.identity.service.WechatSessions;
import com.roamly.identity.vo.AuthTokenVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/auth")
@Tag(name = "认证")
public class AuthController {
    private final WechatSessions sessions;

    public AuthController(WechatSessions sessions) {
        this.sessions = sessions;
    }

    public record WechatLogin(String code) {
        @Override public String toString() { return "WechatLogin[redacted]"; }
    }

    @PostMapping("/wechat-sessions")
    @SecurityRequirements
    @Operation(summary = "微信小程序登录", operationId = "createWechatSession")
    public Result<AuthTokenVO> wechat(@RequestBody WechatLogin request) {
        return Result.ok(sessions.login(request.code()));
    }

    @DeleteMapping("/session")
    @SecurityRequirement(name = "BearerAuth")
    @Operation(summary = "注销当前会话", operationId = "deleteAuthSession")
    @ApiResponses(@ApiResponse(responseCode = "204", description = "当前 Token 已注销"))
    public ResponseEntity<Void> logout() {
        sessions.logout();
        return ResponseEntity.noContent().build();
    }
}
