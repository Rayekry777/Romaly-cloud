package com.roamly.finance;

import com.roamly.clients.ConsumerIdentityClient;
import com.roamly.clients.IdentityClient;
import com.roamly.clients.TradeRefundClient;
import java.time.Clock;
import java.time.ZoneId;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;

/** 拥有支付、退款、账本和结算事实的资金服务。 */
@SpringBootApplication
@MapperScan("com.roamly.finance")
@EnableFeignClients(clients = {ConsumerIdentityClient.class, IdentityClient.class,
        TradeRefundClient.class})
public class FinanceApplication {
    public static void main(String[] args) {
        SpringApplication.run(FinanceApplication.class, args);
    }

    /** 退款申请与租约统一按业务时区生成本地时间。 */
    @Bean Clock financeClock() { return Clock.system(ZoneId.of("Asia/Shanghai")); }
}
