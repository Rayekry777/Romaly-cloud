package com.roamly.content;

import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.platform.PostMediaClient;
import com.roamly.clients.merchant.ShopContentClient;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** Owns community sections, posts, comments and interaction facts. */
@SpringBootApplication(scanBasePackages = "com.roamly.content")
@MapperScan("com.roamly.content.mapper")
@EnableFeignClients(clients = {
        ConsumerIdentityClient.class,
        PostMediaClient.class,
        ShopContentClient.class
})
public class ContentApplication {
    public static void main(String[] args) {
        SpringApplication.run(ContentApplication.class, args);
    }
}
