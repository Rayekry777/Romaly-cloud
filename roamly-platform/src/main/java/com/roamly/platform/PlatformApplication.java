package com.roamly.platform;

import com.roamly.clients.identity.IdentityClient;
import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.merchant.MerchantClient;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** platform独立进程，只扫描本服务组件并通过内部HTTP获取管理员授权。 */
@SpringBootApplication
@EnableFeignClients(clients = {IdentityClient.class, ConsumerIdentityClient.class, MerchantClient.class,
        com.roamly.platform.service.AiRetentionPreview.Endpoint.class})
public class PlatformApplication {
    public static void main(String[] args) { SpringApplication.run(PlatformApplication.class, args); }
}
