package com.roamly.identity;

import com.ray.enums.UserGender;
import com.ray.exception.BusinessException;
import com.ray.mapper.UserMapper;
import com.ray.mapper.UserProfileMapper;
import com.ray.vo.PublicUserProfileVO;
import org.springframework.stereotype.Service;

/** identity资料加content权威计数，不反查会话、不共享外域Mapper。 */
@Service
public class IdentityPublicProfileQueryService {
    private final UserMapper users;
    private final UserProfileMapper profiles;
    private final IdentityProfileDependencies dependencies;
    public IdentityPublicProfileQueryService(UserMapper users,UserProfileMapper profiles,IdentityProfileDependencies dependencies) {
        this.users=users; this.profiles=profiles; this.dependencies=dependencies;
    }
    /** 用户不存在先404；匿名查询仅返回七项公开字段。 */
    public PublicUserProfileVO read(Long userId) {
        var user=users.selectById(userId);
        if (user==null) throw BusinessException.notFound("USER_NOT_FOUND","用户不存在");
        var profile=profiles.selectById(userId);
        var counts=dependencies.counts(userId);
        UserGender gender=UserGender.UNDISCLOSED;
        if (profile!=null) {
            try { gender=UserGender.valueOf(profile.getGender()); }
            catch (IllegalArgumentException | NullPointerException invalid) { /* 旧资料未知性别按保密展示。 */ }
        }
        return new PublicUserProfileVO(userId.toString(),user.getNickName(),user.getIcon(),gender,
                counts.followee(),counts.fans(),counts.postCount());
    }
}
