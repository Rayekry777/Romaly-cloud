package com.roamly.support;

import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.identity.IdentityClient;
import com.roamly.clients.merchant.MerchantClient;
import com.roamly.clients.platform.PlatformAuditClient;
import com.roamly.clients.trade.SupportRefundContextClient;
import com.roamly.clients.trade.SupportTradeContextClient;
import com.roamly.clients.platform.SupportMediaClient;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;

/** 拥有客服工单、消息、附件、标签、转交与已读游标事实的服务。 */
@SpringBootApplication
@EnableFeignClients(clients = {ConsumerIdentityClient.class,
        IdentityClient.class,
        MerchantClient.class, SupportTradeContextClient.class,
        SupportRefundContextClient.class, SupportMediaClient.class,
        PlatformAuditClient.class})
public class SupportApplication {
    public static void main(String[] args) {
        SpringApplication.run(SupportApplication.class, args);
    }

    /** 客服SLA展示统一使用业务时区。 */
    @Bean
    Clock supportClock() {
        return Clock.system(ZoneId.of("Asia/Shanghai"));
    }
}
