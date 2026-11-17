package com.roamly.identity.service.impl;

import cn.dev33.satoken.stp.StpUtil;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.mapper.UserMapper;
import com.roamly.identity.service.UserService;
import com.roamly.identity.vo.UserVO;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.data.redis.connection.BitFieldSubCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/** 只读取identity.user，签到位图使用与单体相同的用户/月键口径。 */
@Service
public class UserServiceImpl implements UserService {
    private static final String SIGN_PREFIX="roamly:user:sign:";

    private final UserMapper users;
    private final StringRedisTemplate redis;

    public UserServiceImpl(UserMapper users, StringRedisTemplate redis) {
        this.users = users;
        this.redis = redis;
    }

    /** 当前会话不存在时由Sa-Token保留原401结构。 */
    @Override
    public UserVO current() {
        return get(StpUtil.getLoginIdAsLong());
    }

    /** 不存在用户返回原USER_NOT_FOUND错误。 */
    @Override
    public UserVO get(Long userId) {
        var user = users.selectById(userId);
        if (user == null) {
            throw BusinessException.notFound("USER_NOT_FOUND", "用户不存在");
        }
        return new UserVO(user.getId().toString(), user.getNickName(), user.getIcon());
    }

    /** 使用Asia/Shanghai JVM日期和本月位图，重复签到保持幂等。 */
    @Override
    public void sign() {
        LocalDate today = LocalDate.now();
        redis.opsForValue().setBit(key(StpUtil.getLoginIdAsLong(), today), today.getDayOfMonth() - 1, true);
    }

    /** 从今天向前读取位图低位，连续统计到首个未签到日。 */
    @Override
    public int streak() {
        LocalDate today = LocalDate.now();
        List<Long> values = redis.opsForValue().bitField(
            key(StpUtil.getLoginIdAsLong(), today),
            BitFieldSubCommands.create().get(
                BitFieldSubCommands.BitFieldType.unsigned(today.getDayOfMonth())).valueAt(0));
        long value = values == null || values.isEmpty() || values.getFirst() == null
            ? 0 : values.getFirst();
        int count = 0;
        while ((value & 1) == 1) {
            count++;
            value >>>= 1;
        }
        return count;
    }

    private String key(Long userId, LocalDate date) {
        return SIGN_PREFIX + userId + ":" + date.format(DateTimeFormatter.ofPattern("yyyyMM"));
    }
}
