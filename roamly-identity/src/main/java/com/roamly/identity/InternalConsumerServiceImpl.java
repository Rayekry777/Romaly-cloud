package com.roamly.identity;

import cn.dev33.satoken.stp.StpUtil;
import com.ray.exception.BusinessException;
import com.ray.mapper.UserMapper;
import com.roamly.api.identity.ConsumerSummary;
import org.springframework.stereotype.Service;

/** 沿用原Sa-Token消费者校验，所有用户事实仅从identity拥有的Mapper读取。 */
@Service
public class InternalConsumerServiceImpl implements InternalConsumerService {
    private final UserMapper users;
    public InternalConsumerServiceImpl(UserMapper users) { this.users=users; }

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
}
