package com.roamly.trade.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 使用trade独立Redis逻辑库提供用户商品锁。 */
@Configuration
public class TradeRedisConfiguration {
    @Bean(destroyMethod = "shutdown")
    RedissonClient tradeRedissonClient(
            @Value("${spring.data.redis.host:localhost}") String host,
            @Value("${spring.data.redis.port:6379}") int port,
            @Value("${spring.data.redis.password:}") String password,
            @Value("${spring.data.redis.database:3}") int database) {
        Config config = new Config();
        var single = config.useSingleServer()
                .setAddress("redis://" + host + ":" + port)
                .setDatabase(database)
                .setConnectionMinimumIdleSize(1)
                .setConnectionPoolSize(4);
        if (password != null && !password.isBlank()) single.setPassword(password);
        return Redisson.create(config);
    }
}
