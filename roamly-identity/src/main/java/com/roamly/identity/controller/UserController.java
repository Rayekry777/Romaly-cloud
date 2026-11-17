package com.roamly.identity.controller;

import com.roamly.identity.dto.PasswordChangeDTO;
import com.roamly.identity.dto.PhoneChangeDTO;
import com.roamly.identity.dto.PhoneSmsCodeDTO;
import com.roamly.identity.dto.NicknameUpdateDTO;
import com.roamly.identity.dto.UserProfileUpdateDTO;
import com.roamly.identity.result.ErrorResult;
import com.roamly.identity.result.Result;
import com.roamly.identity.service.UserAccountSecurityService;
import com.roamly.identity.service.UserProfileService;
import com.roamly.identity.service.UserService;
import com.roamly.identity.vo.SignStreakVO;
import com.roamly.identity.vo.UserVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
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
    @ApiResponse(responseCode = "404", description = "账号不存在",
        content = @Content(schema = @Schema(implementation = ErrorResult.class)))
})
public class UserController {
    private final UserAccountSecurityService securityService;
    private final UserService userService;
    private final UserProfileService userServiceProfile;
    private final com.roamly.identity.service.IdentityPublicProfileQueryService publicProfiles;
    private final com.roamly.identity.service.IdentityCityPreferenceService cityPreferences;
    private final com.roamly.identity.service.IdentityAvatarService avatars;

    public UserController(UserAccountSecurityService securityService, UserService userService,
            UserProfileService userServiceProfile, com.roamly.identity.service.IdentityPublicProfileQueryService publicProfiles,
            com.roamly.identity.service.IdentityCityPreferenceService cityPreferences, com.roamly.identity.service.IdentityAvatarService avatars) {
        this.securityService = securityService;
        this.userService = userService;
        this.userServiceProfile = userServiceProfile;
        this.publicProfiles = publicProfiles; this.cityPreferences = cityPreferences;
        this.avatars = avatars;
    }

    /** 更新本人头像，确认跨服务绑定后返回现有私有资料结构。 */
    @PutMapping("/me/avatar")
    @Operation(summary="更新本人头像",operationId="updateCurrentUserAvatar")
    @ApiResponses({@ApiResponse(responseCode="200",description="头像引用与媒体绑定已确认",useReturnTypeSchema=true),
        @ApiResponse(responseCode="403",description="媒体不属于当前用户",content=@Content(schema=@Schema(implementation=ErrorResult.class))),
        @ApiResponse(responseCode="503",description="媒体依赖或头像恢复暂不可用",content=@Content(schema=@Schema(implementation=ErrorResult.class)))})
    public Result<com.roamly.identity.vo.CurrentUserProfileVO> updateAvatar(@Valid @RequestBody com.roamly.identity.dto.AvatarUpdateDTO request) {
        log.info("[消费者头像] 请求替换本人头像");
        return Result.ok(avatars.update(request));
    }

    /** 查询当前登录消费者摘要。 */
    @GetMapping("/me")
    @Operation(summary = "查询当前用户", operationId = "getCurrentUser")
    @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true)
    public Result<UserVO> me() {
        return Result.ok(userService.current());
    }

    /** 查询公开消费者摘要，不返回手机号或安全字段。 */
    @GetMapping("/{userId}")
    @SecurityRequirements
    @Operation(summary = "查询用户摘要", operationId = "getUser")
    @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true)
    public Result<UserVO> user(@PathVariable Long userId) {
        return Result.ok(userService.get(userId));
    }

    /** 匿名读取公开主页，无效Bearer也不改变此公开接口的认证语义。 */
    @GetMapping("/{userId}/profile")
    @SecurityRequirements
    @Operation(summary="查询用户资料",operationId="getUserProfile")
    @ApiResponses({@ApiResponse(responseCode="200",description="公开资料",useReturnTypeSchema=true),
        @ApiResponse(responseCode="400",description="用户ID无效",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.identity.result.ErrorResult.class))),@ApiResponse(responseCode="503",description="公开资料统计服务不可用",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.identity.result.ErrorResult.class)))})
    public Result<com.roamly.identity.vo.PublicUserProfileVO> profile(
            @io.swagger.v3.oas.annotations.Parameter(description="用户ID") @PathVariable String userId) {
        log.debug("[公开资料] 查询用户主页");
        return Result.ok(publicProfiles.read(com.roamly.identity.utils.converter.IdUtils.parse(userId,"userId")));
    }

    /** 校验当前启用城市后更新内部偏好，成功无响应体。 */
    @PutMapping("/me/city-preference")
    @Operation(summary="同步内部城市偏好",operationId="updateCurrentUserCityPreference")
    @ApiResponses({@ApiResponse(responseCode="204",description="更新成功"),
        @ApiResponse(responseCode="503",description="城市服务不可用",content=@io.swagger.v3.oas.annotations.media.Content(
            schema=@io.swagger.v3.oas.annotations.media.Schema(implementation=com.roamly.identity.result.ErrorResult.class)))})
    public ResponseEntity<Void> updateCityPreference(@Valid @RequestBody com.roamly.identity.dto.CityPreferenceUpdateDTO request) {
        log.info("[城市偏好] 请求更新内部偏好");
        cityPreferences.update(request);
        return ResponseEntity.noContent().build();
    }

    /** 查询本人私有资料。 */
    @GetMapping("/me/profile")
    @Operation(summary = "查询本人个人资料", operationId = "getCurrentUserProfile")
    @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true)
    public Result<com.roamly.identity.vo.CurrentUserProfileVO> currentProfile() {
        log.debug("[消费者资料] 查询本人资料");
        return Result.ok(userServiceProfile.currentProfile());
    }

    /** 更新本人性别和生日。 */
    @PutMapping("/me/profile")
    @Operation(summary = "更新本人性别和生日", operationId = "updateCurrentUserProfile")
    @ApiResponse(responseCode = "200", description = "更新成功", useReturnTypeSchema = true)
    public Result<com.roamly.identity.vo.CurrentUserProfileVO> updateProfile(@Valid @RequestBody UserProfileUpdateDTO request) {
        log.info("[消费者资料] 请求更新性别和生日");
        return Result.ok(userServiceProfile.updateProfile(request));
    }

    /** 更新本人昵称，每个上海自然日最多一次。 */
    @PutMapping("/me/nickname")
    @Operation(summary = "更新本人昵称", operationId = "updateCurrentUserNickname")
    @ApiResponse(responseCode = "200", description = "更新成功", useReturnTypeSchema = true)
    public Result<com.roamly.identity.vo.CurrentUserProfileVO> updateNickname(@Valid @RequestBody NicknameUpdateDTO request) {
        log.info("[消费者资料] 请求更新昵称");
        return Result.ok(userServiceProfile.updateNickname(request));
    }

    /** 记录当前消费者今日签到。 */
    @PutMapping("/me/check-ins/today")
    @Operation(summary = "今日签到", operationId = "checkInToday")
    @ApiResponse(responseCode = "204", description = "签到成功")
    public ResponseEntity<Void> checkIn() {
        userService.sign();
        return ResponseEntity.noContent().build();
    }

    /** 查询当前消费者连续签到天数。 */
    @GetMapping("/me/check-ins/streak")
    @Operation(summary = "查询连续签到天数", operationId = "getCheckInStreak")
    @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true)
    public Result<SignStreakVO> streak() {
        return Result.ok(new SignStreakVO(userService.streak()));
    }

    /** 向未占用的新手机号发送专用于换绑的验证码。 */
    @PostMapping("/me/phone-change/sms-codes")
    @Operation(summary = "发送新手机号换绑验证码", operationId = "sendCurrentUserPhoneChangeCode")
    @ApiResponse(responseCode = "204", description = "操作成功，无响应体")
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
    @ApiResponse(responseCode = "204", description = "操作成功，无响应体")
    public ResponseEntity<Void> changePhone(@Valid @RequestBody PhoneChangeDTO request) {
        log.info("[消费者账号] 请求换绑手机号");
        securityService.changePhone(request);
        return ResponseEntity.noContent().build();
    }

    /** 向当前手机号发送专用于改密的验证码。 */
    @PostMapping("/me/password-change/sms-codes")
    @Operation(summary = "发送本人密码修改验证码", operationId = "sendCurrentUserPasswordChangeCode")
    @ApiResponse(responseCode = "204", description = "操作成功，无响应体")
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
    @ApiResponse(responseCode = "204", description = "操作成功，无响应体")
    public ResponseEntity<Void> changePassword(@Valid @RequestBody PasswordChangeDTO request) {
        log.info("[消费者账号] 请求修改密码");
        securityService.changePassword(request);
        return ResponseEntity.noContent().build();
    }
}
