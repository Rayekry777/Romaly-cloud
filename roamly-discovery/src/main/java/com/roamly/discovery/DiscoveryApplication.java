package com.roamly.discovery;

import com.roamly.discovery.client.MerchantDiscoveryReferenceClient;
import com.roamly.discovery.client.ProductDiscoverySnapshotClient;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** Runs the discovery projection reader without access to another service's database. */
@SpringBootApplication
@EnableFeignClients(clients = {MerchantDiscoveryReferenceClient.class, ProductDiscoverySnapshotClient.class})
public class DiscoveryApplication {
    public static void main(String[] args) {
        SpringApplication.run(DiscoveryApplication.class, args);
    }
}
