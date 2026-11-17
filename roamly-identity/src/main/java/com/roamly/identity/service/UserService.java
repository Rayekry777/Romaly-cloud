package com.roamly.identity.service;

import com.roamly.identity.vo.UserVO;

/** 消费者摘要和签到业务；不跨库查询其他服务资料。 */
public interface UserService {
    /** 查询当前登录消费者摘要。 */
    UserVO current();

    /** 查询公开消费者摘要。 */
    UserVO get(Long userId);

    /** 记录今日签到。 */
    void sign();

    /** 查询当前连续签到天数。 */
    int streak();
}
