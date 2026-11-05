package com.roamly.finance;

import com.roamly.clients.ConsumerIdentityClient;
import com.roamly.clients.IdentityClient;
import com.roamly.clients.MerchantClient;
import com.roamly.clients.MerchantAfterSalesClient;
import com.roamly.clients.TradeRefundClient;
import com.roamly.clients.TradeRefundReadClient;
import com.roamly.clients.TradeManagedRefundClient;
import com.roamly.clients.TradeFinanceClient;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;

/** 拥有支付、退款、账本和结算事实的资金服务。 */
@SpringBootApplication
@EnableFeignClients(clients = {ConsumerIdentityClient.class, IdentityClient.class,
        MerchantClient.class, MerchantAfterSalesClient.class, TradeRefundClient.class,
        TradeRefundReadClient.class, TradeManagedRefundClient.class, TradeFinanceClient.class})
public class FinanceApplication {
    public static void main(String[] args) {
        SpringApplication.run(FinanceApplication.class, args);
    }

    /** 退款申请与租约统一按业务时区生成本地时间。 */
    @Bean Clock financeClock() { return Clock.system(ZoneId.of("Asia/Shanghai")); }
}
