package com.roamly.identity.transaction;

import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.mapper.UserProfileMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 仅在identity本地短事务更新已有资料，不跨HTTP持有数据库锁。 */
@Service
public class IdentityCityPreferenceTransaction {
    private final UserProfileMapper profiles;
    public IdentityCityPreferenceTransaction(UserProfileMapper profiles) { this.profiles=profiles; }
    /** 资料缺失不自动创建，只更新当前用户内部城市。 */
    @Transactional
    public void update(Long userId,String cityCode) {
        var profile=profiles.selectById(userId);
        if (profile==null) throw BusinessException.notFound("USER_PROFILE_NOT_FOUND","用户资料不存在");
        // 仅改城市，防止与性别/生日的并发修改互相覆盖。
        profiles.update(null,com.baomidou.mybatisplus.core.toolkit.Wrappers.<com.roamly.identity.entity.UserProfile>lambdaUpdate()
                .eq(com.roamly.identity.entity.UserProfile::getUserId,userId).set(com.roamly.identity.entity.UserProfile::getCurrentCityCode,cityCode));
    }
}
