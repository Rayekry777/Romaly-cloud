package com.roamly.trade.config;

import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 为订单等trade事实提供全局Long ID。 */
@Configuration
public class TradeIdentifierConfiguration {
    @Bean IdentifierGenerator tradeIdentifierGenerator() {
        return DefaultIdentifierGenerator.getInstance();
    }
}
