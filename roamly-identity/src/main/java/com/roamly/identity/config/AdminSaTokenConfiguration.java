package com.roamly.identity.config;

import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/** 隔离消费者与管理员的 Sa-Token 登录域。 */
@Configuration
public class AdminSaTokenConfiguration {
    /** 提供消费者默认会话逻辑。 */
    @Bean("consumerStpLogic")
    @Primary
    public StpLogic consumerStpLogic() {
        return new StpLogic("consumer-wx-v1");
    }

    /** 提供管理员独立会话逻辑，避免管理员令牌被消费者接口接受。 */
    @Bean("adminStpLogic")
    public StpLogic adminStpLogic() {
        return new StpLogic("admin");
    }
}
