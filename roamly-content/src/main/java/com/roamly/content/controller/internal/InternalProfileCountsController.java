package com.roamly.content.controller.internal;

import com.roamly.content.repository.ProfileCountsRepository;
import com.roamly.content.security.InternalProfileCountsFilter;

import com.roamly.content.utils.converter.IdUtils;
import com.roamly.api.content.UserProfileCounts;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.responses.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

/** identity公开主页专用统计，只接受独立服务身份。 */
@RestController
@Tag(name="内部公开资料统计")
@SecurityRequirement(name="ServiceIdentity")
public class InternalProfileCountsController {
    private final ProfileCountsRepository repository;
    public InternalProfileCountsController(ProfileCountsRepository repository) { this.repository=repository; }
    /** 返回三个当前计数，空关系为零，查询故障不返回伪造零值。 */
    @GetMapping("/internal/v1/users/{userId}/profile-counts")
    @Operation(summary="读取公开主页统计",operationId="getUserProfileCounts")
    @ApiResponses({@ApiResponse(responseCode="200",description="最小权威计数",useReturnTypeSchema=true),
        @ApiResponse(responseCode="400",description="用户ID无效",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.content.result.ErrorResult.class))),@ApiResponse(responseCode="401",description="服务身份无效或重放",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.content.result.ErrorResult.class))),
        @ApiResponse(responseCode="403",description="服务范围不允许",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.content.result.ErrorResult.class))),@ApiResponse(responseCode="503",description="查询或身份存储不可用",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.content.result.ErrorResult.class)))})
    public UserProfileCounts read(@Parameter(description="正Long字符串",required=true)
            @PathVariable @jakarta.validation.constraints.Pattern(regexp="[1-9][0-9]*") String userId,
            @Parameter(hidden=true) @RequestAttribute(value=InternalProfileCountsFilter.VERIFIED_PATH,required=false) String verifiedPath) {
        if (!("/internal/v1/users/"+userId+"/profile-counts").equals(verifiedPath))
            throw new com.roamly.content.exception.BusinessException(401,"INVALID_SERVICE_IDENTITY","内部服务请求未通过验证");
        // 与签名Filter的路径范围一致，禁止01/+1等别名绕过门禁后解析为有效用户。
        if (userId == null || !userId.matches("[1-9][0-9]*"))
            throw com.roamly.content.exception.BusinessException.badRequest("INVALID_ID","userId必须是正整数字符串");
        try { return repository.read(IdUtils.parse(userId,"userId")); }
        catch (org.springframework.dao.DataAccessException exception) {
            throw new com.roamly.content.exception.BusinessException(503,"CONTENT_PROFILE_SERVICE_UNAVAILABLE","公开资料统计服务暂不可用");
        }
    }
}
