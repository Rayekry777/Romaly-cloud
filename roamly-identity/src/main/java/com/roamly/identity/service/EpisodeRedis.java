package com.roamly.identity.service;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** 仅用于同步删除平台诊断，独立连接 DB 2，不改变身份服务 DB 0 的连接或默认模板。 */
@Component
final class EpisodeRedis {
    private final LettuceConnectionFactory connections;
    private final StringRedisTemplate template;

    EpisodeRedis(@Value("${spring.data.redis.host}") String host,
                 @Value("${spring.data.redis.port:6379}") int port,
                 @Value("${spring.data.redis.password:}") String password,
                 @Value("${spring.data.redis.username:}") String username) {
        var server = new RedisStandaloneConfiguration(host, port);
        server.setDatabase(2);
        if (!username.isBlank()) server.setUsername(username);
        if (!password.isEmpty()) server.setPassword(password);
        connections = new LettuceConnectionFactory(server);
        connections.afterPropertiesSet();
        template = new StringRedisTemplate(connections);
    }

    StringRedisTemplate template() {
        return template;
    }

    @PreDestroy
    void close() {
        connections.destroy();
    }
}
