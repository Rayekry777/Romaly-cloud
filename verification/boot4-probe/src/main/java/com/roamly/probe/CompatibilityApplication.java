package com.roamly.probe;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Isolated Boot 4 compatibility application; exposes no Roamly business endpoint. */
@SpringBootApplication
public class CompatibilityApplication {
    public static void main(String[] args) {
        SpringApplication.run(CompatibilityApplication.class, args);
    }
}
