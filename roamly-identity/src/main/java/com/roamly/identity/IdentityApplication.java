package com.roamly.identity;

import com.roamly.clients.platform.PlatformAuditClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Owns consumers, their profiles and administrators; no foreign mappers are scanned. */
@SpringBootApplication(scanBasePackages = "com.roamly.identity")
@EnableFeignClients(clients={com.roamly.identity.client.LearningCatalog.Shops.class,
        com.roamly.identity.client.LearningCatalog.Products.class, com.roamly.identity.client.LearningCatalog.History.class,
        com.roamly.identity.client.SubscriptionFacts.Trade.class,
        com.roamly.identity.client.SubscriptionFacts.Finance.class,
        com.roamly.identity.client.SubscriptionFacts.Support.class,
        PlatformAuditClient.class,com.roamly.clients.content.ContentUserProfileClient.class,com.roamly.clients.merchant.MerchantProfileCityClient.class,com.roamly.clients.platform.UserAvatarMediaClient.class})
@MapperScan("com.roamly.identity.mapper")
public class IdentityApplication {
    public static void main(String[] args) { SpringApplication.run(IdentityApplication.class,args); }
}
