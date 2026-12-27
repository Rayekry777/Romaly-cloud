package com.roamly.identity.controller.internal;

import com.roamly.identity.service.AdminAuthService;
import com.roamly.identity.vo.AdminAuthTokenVO;
import com.roamly.identity.exception.BusinessException;
import io.swagger.v3.oas.annotations.Hidden;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

/** 仅供独立管理服务访问。换票必须回查控制节点，拒绝调用者直接传入管理员 ID。 */
@Slf4j
@Hidden
@RestController
@ConditionalOnProperty(name = "roamly.control.bridge-enabled", havingValue = "true")
public class ControlBridgeController {
    private final AdminAuthService auth;
    private final String secret;
    private final URI consume;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    public ControlBridgeController(AdminAuthService auth, @Value("${ROAMLY_CONTROL_URL}") String base,
            @Value("${ROAMLY_BRIDGE_TOKEN}") String secret) {
        if (secret.isBlank() || secret.length() < 32) throw new IllegalStateException("统一认证换票凭据未正确设置");
        this.auth = auth;
        this.secret = secret;
        this.consume = URI.create(base + "/internal/bindings/cloud/consume");
    }

    /** 连接仅在私网受信通道开放。票据过期、重用或不属于本环境时拒绝。 */
    @PostMapping(value = "/control-bridge/admin/exchange", consumes = "text/plain")
    public AdminAuthTokenVO exchange(@RequestHeader("X-Control-Bridge") String proof, @RequestBody String ticket) {
        if (!MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8), proof.getBytes(StandardCharsets.UTF_8))
                || !ticket.matches("[a-f0-9-]{36}")) {
            throw new BusinessException(403, "SSO_DENIED", "换票失败");
        }
        try {
            var request = HttpRequest.newBuilder(consume).timeout(Duration.ofSeconds(4))
                    .header("X-Control-Bridge", secret).header("Content-Type", "text/plain")
                    .POST(HttpRequest.BodyPublishers.ofString(UUID.fromString(ticket).toString())).build();
            var result = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (result.statusCode() != 200 || !result.body().matches("[1-9][0-9]{0,18}")) {
                throw new BusinessException(403, "SSO_DENIED", "登录票据已失效");
            }
            log.info("[管理登录] 已核验当前环境的统一认证票据");
            return auth.exchangeVerifiedTicket(Long.parseLong(result.body()));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(503, "SSO_UNAVAILABLE", "统一认证服务暂不可用");
        } catch (java.io.IOException | IllegalArgumentException ex) {
            throw new BusinessException(503, "SSO_UNAVAILABLE", "统一认证服务暂不可用");
        }
    }
}
