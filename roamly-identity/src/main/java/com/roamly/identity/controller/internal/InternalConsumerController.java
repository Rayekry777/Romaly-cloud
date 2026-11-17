package com.roamly.identity.controller.internal;

import com.roamly.identity.service.InternalConsumerService;

import com.roamly.identity.result.ErrorResult;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.identity.ConsumerContentProfile;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

/** 提供消费者权威只读能力，服务权限在独立门禁校验，用户会话仍由Sa-Token验证。 */
@RestController
@lombok.extern.slf4j.Slf4j
@RequestMapping("/internal/v1/consumers")
@Tag(name="内部消费者身份")
@ApiResponses({@ApiResponse(responseCode="200",description="权威摘要",useReturnTypeSchema=true),
    @ApiResponse(responseCode="401",description="服务签名或用户会话无效",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
    @ApiResponse(responseCode="403",description="服务无此能力权限",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
    @ApiResponse(responseCode="404",description="用户不存在",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
    @ApiResponse(responseCode="503",description="身份依赖不可用",content=@Content(schema=@Schema(implementation=ErrorResult.class)))})
public class InternalConsumerController {
    private final InternalConsumerService service;
    public InternalConsumerController(InternalConsumerService service) { this.service=service; }

    /** 服务签名不能替代消费者会话；每次都读取当前会话及用户事实。 */
    @GetMapping("/session")
    @Operation(summary="校验当前消费者会话",operationId="verifyConsumerSession")
    @SecurityRequirement(name="ServiceIdentity")
    @SecurityRequirement(name="BearerAuth")
    public ConsumerSummary session() {
        log.debug("[内部身份] 校验消费者会话");
        return service.session();
    }

    /** 服务能力范围内读取指定消费者公开摘要，不返回账号安全字段。 */
    @GetMapping("/{userId}")
    @Operation(summary="读取消费者最小摘要",operationId="getConsumerSummary")
    @SecurityRequirement(name="ServiceIdentity")
    public ConsumerSummary summary(@Parameter(description="正整数用户ID") @PathVariable Long userId) {
        log.debug("[内部身份] 读取消费者摘要，userId={}",userId);
        return service.summary(userId);
    }

    /** 返回动态发布位置判断所需的当前城市，不返回其他私有资料。 */
    @GetMapping("/{userId}/content-profile")
    @Operation(summary="读取内容发布资料",operationId="getConsumerContentProfile")
    @SecurityRequirement(name="ServiceIdentity")
    public ConsumerContentProfile contentProfile(
            @Parameter(description="正整数用户ID") @PathVariable Long userId) {
        log.debug("[内部身份] 读取内容发布资料，userId={}",userId);
        return service.contentProfile(userId);
    }
}
