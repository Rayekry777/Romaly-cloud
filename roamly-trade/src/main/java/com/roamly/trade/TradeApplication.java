package com.roamly.trade;

import com.roamly.clients.ConsumerIdentityClient;
import com.roamly.clients.ProductTradeClient;
import com.roamly.clients.ShopTradeClient;
import com.roamly.clients.FinancePaymentClient;
import com.roamly.clients.FinanceRedemptionClient;
import com.roamly.clients.FinanceRedemptionReadClient;
import com.roamly.clients.MerchantClient;
import com.roamly.clients.IdentityClient;
import java.time.Clock;
import java.time.ZoneId;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;

/** 拥有订单、用户券与核销事实的交易服务。 */
@SpringBootApplication(scanBasePackages = {"com.roamly.trade", "com.ray"})
@MapperScan("com.roamly.trade")
@EnableFeignClients(clients = {ConsumerIdentityClient.class, ProductTradeClient.class,
        ShopTradeClient.class, FinancePaymentClient.class, FinanceRedemptionClient.class,
        MerchantClient.class, IdentityClient.class, FinanceRedemptionReadClient.class})
public class TradeApplication {
    public static void main(String[] args) { SpringApplication.run(TradeApplication.class,args); }

    /** 统一使用业务所在时区计算订单确认与支付截止时间。 */
    @Bean Clock tradeClock() { return Clock.system(ZoneId.of("Asia/Shanghai")); }
}
