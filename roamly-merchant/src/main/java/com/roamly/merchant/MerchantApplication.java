package com.roamly.merchant;

import com.roamly.clients.*;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** Owns merchant accounts, shops, geography and reviews. */
@SpringBootApplication(scanBasePackages = {"com.roamly.merchant", "com.ray"})
@MapperScan("com.ray.mapper")
@EnableFeignClients(clients = {PlatformMediaClient.class,ReviewMediaClient.class,IdentityClient.class,
        ConsumerIdentityClient.class,TradeEligibilityClient.class,PlatformAuditClient.class,
        ProductShopApplicabilityClient.class})
public class MerchantApplication {
    public static void main(String[] args) {
        SpringApplication.run(MerchantApplication.class, args);
    }
}
