package com.leadsrelay;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class LeadsRelayApplication {
    public static void main(String[] args) {
        SpringApplication.run(LeadsRelayApplication.class, args);
    }
}

