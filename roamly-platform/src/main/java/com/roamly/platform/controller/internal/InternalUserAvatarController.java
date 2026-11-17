package com.roamly.platform.controller.internal;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.security.InternalUserAvatarFilter;
import com.roamly.platform.service.UserAvatarMediaService;

import com.roamly.api.platform.UserAvatarBindingCommand;
import com.roamly.api.platform.UserAvatarBindingSnapshot;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

/** identity独立消费者头像事务协议，验证服务端原路径后才执行业务。 */
@RestController @Tag(name="内部消费者头像") @SecurityRequirement(name="ServiceIdentity")
@ConditionalOnProperty(prefix="ray.storage",name="enabled",havingValue="true")
@ApiResponses({@ApiResponse(responseCode="200",description="操作权威回执",useReturnTypeSchema=true),
    @ApiResponse(responseCode="400",description="无效命令或幂等键"),@ApiResponse(responseCode="401",description="无效服务身份或重放"),
    @ApiResponse(responseCode="403",description="服务范围或媒体归属拒绝"),@ApiResponse(responseCode="404",description="媒体或操作不存在"),
    @ApiResponse(responseCode="409",description="用途、绑定或操作状态冲突"),@ApiResponse(responseCode="503",description="身份或数据库暂不可用")})
public class InternalUserAvatarController {
    private final UserAvatarMediaService service;
    public InternalUserAvatarController(UserAvatarMediaService service) { this.service=service; }
    /** 准备头像绑定。 */
    @PostMapping(InternalUserAvatarFilter.PREPARE) @Operation(operationId="prepareUserAvatarMedia",summary="准备消费者头像")
    public UserAvatarBindingSnapshot prepare(@Valid @RequestBody UserAvatarBindingCommand command,@RequestHeader("Idempotency-Key") String key,
            @Parameter(hidden=true) @RequestAttribute(value=InternalUserAvatarFilter.VERIFIED,required=false) String verified) {
        guard(verified,InternalUserAvatarFilter.PREPARE,key,command.operationId()+".prepare");return service.prepare(command);
    }
    /** 确认已提交引用的头像绑定。 */
    @PostMapping(InternalUserAvatarFilter.COMMIT) @Operation(operationId="commitUserAvatarMedia",summary="确认消费者头像")
    public UserAvatarBindingSnapshot commit(@Valid @RequestBody UserAvatarBindingCommand command,@RequestHeader("Idempotency-Key") String key,
            @Parameter(hidden=true) @RequestAttribute(value=InternalUserAvatarFilter.VERIFIED,required=false) String verified) {
        guard(verified,InternalUserAvatarFilter.COMMIT,key,command.operationId()+".commit");return service.commit(command);
    }
    /** 取消未提交操作或保存取消墓碑。 */
    @PostMapping(InternalUserAvatarFilter.ROLLBACK) @Operation(operationId="rollbackUserAvatarMedia",summary="取消消费者头像")
    public UserAvatarBindingSnapshot rollback(@Valid @RequestBody UserAvatarBindingCommand command,@RequestHeader("Idempotency-Key") String key,
            @Parameter(hidden=true) @RequestAttribute(value=InternalUserAvatarFilter.VERIFIED,required=false) String verified) {
        guard(verified,InternalUserAvatarFilter.ROLLBACK,key,command.operationId()+".rollback");return service.rollback(command);
    }
    /** 读取操作事实，不携带命令幂等键。 */
    @PostMapping(InternalUserAvatarFilter.SNAPSHOT) @Operation(operationId="getUserAvatarMediaSnapshot",summary="读取消费者头像操作")
    public UserAvatarBindingSnapshot snapshot(@Valid @RequestBody UserAvatarBindingCommand command,
            @Parameter(hidden=true) @RequestAttribute(value=InternalUserAvatarFilter.VERIFIED,required=false) String verified) {
        guard(verified,InternalUserAvatarFilter.SNAPSHOT,null,null);return service.snapshot(command);
    }
    private void guard(String verified,String expected,String key,String expectedKey) {
        if(!expected.equals(verified)) throw new BusinessException(401,"INVALID_SERVICE_IDENTITY","内部服务请求未通过验证");
        if(!java.util.Objects.equals(key,expectedKey)) throw BusinessException.badRequest("INVALID_IDEMPOTENCY_KEY","头像命令幂等键无效");
    }
}
