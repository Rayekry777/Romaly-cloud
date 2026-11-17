package com.roamly.identity.service.impl;

import com.roamly.identity.service.InternalConsumerService;

import cn.dev33.satoken.stp.StpUtil;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.mapper.UserMapper;
import com.roamly.identity.mapper.UserProfileMapper;
import com.roamly.api.identity.ConsumerContentProfile;
import com.roamly.api.identity.ConsumerSummary;
import org.springframework.stereotype.Service;

/** 沿用原Sa-Token消费者校验，所有用户事实仅从identity拥有的Mapper读取。 */
@Service
public class InternalConsumerServiceImpl implements InternalConsumerService {
    private static final String DEFAULT_CITY_CODE = "310100";
    private final UserMapper users;
    private final UserProfileMapper profiles;
    public InternalConsumerServiceImpl(UserMapper users, UserProfileMapper profiles) {
        this.users=users;
        this.profiles=profiles;
    }

    /** 服务身份不能替代消费者会话或即时注销检查。 */
    @Override public ConsumerSummary session() {
        StpUtil.checkLogin();return summary(StpUtil.getLoginIdAsLong());
    }

    /** 只映射允许跨服务传递的公开摘要，缺失用户沿用原错误码。 */
    @Override public ConsumerSummary summary(Long userId) {
        var user=users.selectById(userId);
        if(user==null) throw BusinessException.notFound("USER_NOT_FOUND","用户不存在");
        return new ConsumerSummary(user.getId().toString(),user.getNickName(),user.getIcon());
    }

    /** 只返回content所需城市字段，不暴露生日、手机号或账号安全信息。 */
    @Override public ConsumerContentProfile contentProfile(Long userId) {
        var user=users.selectById(userId);
        if(user==null) throw BusinessException.notFound("USER_NOT_FOUND","用户不存在");
        var profile=profiles.selectById(userId);
        String city=profile==null || profile.getCurrentCityCode()==null
                ? DEFAULT_CITY_CODE : profile.getCurrentCityCode();
        return new ConsumerContentProfile(userId.toString(),city);
    }
}
