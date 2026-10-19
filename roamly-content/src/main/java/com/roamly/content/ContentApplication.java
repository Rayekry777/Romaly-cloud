package com.roamly.content;

import com.roamly.clients.ConsumerIdentityClient;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** Owns community sections, posts, comments and interaction facts. */
@SpringBootApplication(scanBasePackages = {"com.roamly.content", "com.ray"})
@MapperScan("com.ray.mapper")
@EnableFeignClients(clients = ConsumerIdentityClient.class)
public class ContentApplication {
    public static void main(String[] args) {
        SpringApplication.run(ContentApplication.class, args);
    }
}
