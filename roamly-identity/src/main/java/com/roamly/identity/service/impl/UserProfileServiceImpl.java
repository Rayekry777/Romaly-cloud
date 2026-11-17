package com.roamly.identity.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.roamly.identity.dto.NicknameUpdateDTO;
import com.roamly.identity.dto.UserProfileUpdateDTO;
import com.roamly.identity.entity.User;
import com.roamly.identity.entity.UserProfile;
import com.roamly.identity.enums.UserGender;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.mapper.UserMapper;
import com.roamly.identity.mapper.UserProfileMapper;
import com.roamly.identity.security.CurrentUserProvider;
import com.roamly.identity.service.UserProfileService;
import com.roamly.identity.vo.CurrentUserProfileVO;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 维护 identity 自有的消费者资料和昵称每日限频。 */
@Service
public class UserProfileServiceImpl implements UserProfileService {
    private static final ZoneId CHINA_ZONE = ZoneId.of("Asia/Shanghai");
    private final UserMapper users;
    private final UserProfileMapper profiles;
    private final CurrentUserProvider currentUser;

    public UserProfileServiceImpl(UserMapper users, UserProfileMapper profiles, CurrentUserProvider currentUser) {
        this.users = users;
        this.profiles = profiles;
        this.currentUser = currentUser;
    }

    /** 查询当前账号、资料和昵称下一次可修改时间。 */
    @Override
    public CurrentUserProfileVO currentProfile() {
        return toView(requireUser(currentUser.requireUserId()));
    }

    /** 更新性别和生日，生日不得晚于上海自然日今天。 */
    @Override
    @Transactional
    public CurrentUserProfileVO updateProfile(UserProfileUpdateDTO request) {
        Long userId = currentUser.requireUserId();
        if (request.birthday() != null && request.birthday().isAfter(LocalDate.now(CHINA_ZONE))) {
            throw BusinessException.badRequest("BIRTHDAY_IN_FUTURE", "生日不能晚于今天");
        }
        UserProfile profile = profiles.selectById(userId);
        if (profile == null) throw BusinessException.notFound("USER_PROFILE_NOT_FOUND", "用户资料不存在");
        profile.setGender(request.gender().name()).setBirthday(request.birthday());
        profiles.updateById(profile);
        return toView(requireUser(userId));
    }

    /** 通过条件更新避免并发请求绕过每天一次昵称限制。 */
    @Override
    @Transactional
    public CurrentUserProfileVO updateNickname(NicknameUpdateDTO request) {
        Long userId = currentUser.requireUserId();
        String nickname = request.nickName().trim();
        if (nickname.length() < 2 || nickname.length() > 16) {
            throw BusinessException.badRequest("NICKNAME_INVALID", "昵称长度必须为2至16个字符");
        }
        User user = requireUser(userId);
        if (nickname.equals(user.getNickName())) {
            throw BusinessException.badRequest("NICKNAME_UNCHANGED", "新昵称不能与当前昵称相同");
        }
        LocalDateTime now = LocalDateTime.now(CHINA_ZONE);
        LocalDateTime today = now.toLocalDate().atStartOfDay();
        int affected = users.update(null, Wrappers.<User>lambdaUpdate()
            .eq(User::getId, userId)
            .and(w -> w.isNull(User::getNicknameUpdatedAt).or().lt(User::getNicknameUpdatedAt, today))
            .set(User::getNickName, nickname)
            .set(User::getNicknameUpdatedAt, now));
        if (affected != 1) throw new BusinessException(429, "NICKNAME_CHANGE_LIMITED", "昵称每天只能修改一次");
        return toView(requireUser(userId));
    }

    private User requireUser(Long userId) {
        User user = users.selectById(userId);
        if (user == null) throw BusinessException.notFound("USER_NOT_FOUND", "用户不存在");
        return user;
    }

    private CurrentUserProfileVO toView(User user) {
        UserProfile profile = profiles.selectById(user.getId());
        UserGender gender = profile == null ? UserGender.UNDISCLOSED : gender(profile.getGender());
        LocalDateTime now = LocalDateTime.now(CHINA_ZONE);
        LocalDateTime changed = user.getNicknameUpdatedAt();
        boolean editable = changed == null || changed.toLocalDate().isBefore(now.toLocalDate());
        LocalDateTime editableAt = editable ? null : now.toLocalDate().plusDays(1).atStartOfDay();
        return new CurrentUserProfileVO(user.getId().toString(), user.getNickName(), user.getIcon(), user.getPhone(),
            gender, profile == null ? null : profile.getBirthday(), editable, editableAt);
    }

    private UserGender gender(String value) {
        try { return UserGender.valueOf(value); }
        catch (IllegalArgumentException | NullPointerException ignored) { return UserGender.UNDISCLOSED; }
    }
}
