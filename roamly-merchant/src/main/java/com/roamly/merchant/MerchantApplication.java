package com.roamly.merchant;

import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.identity.IdentityClient;
import com.roamly.clients.platform.PlatformAuditClient;
import com.roamly.clients.platform.PlatformMediaClient;
import com.roamly.clients.product.ProductShopApplicabilityClient;
import com.roamly.clients.platform.ReviewMediaClient;
import com.roamly.clients.trade.TradeEligibilityClient;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** Owns merchant accounts, shops, geography and reviews. */
@SpringBootApplication(scanBasePackages = "com.roamly.merchant")
@MapperScan("com.roamly.merchant.mapper")
@EnableFeignClients(clients = {PlatformMediaClient.class,ReviewMediaClient.class,IdentityClient.class,
        ConsumerIdentityClient.class,TradeEligibilityClient.class,PlatformAuditClient.class,
        ProductShopApplicabilityClient.class})
public class MerchantApplication {
    public static void main(String[] args) {
        SpringApplication.run(MerchantApplication.class, args);
    }
}
