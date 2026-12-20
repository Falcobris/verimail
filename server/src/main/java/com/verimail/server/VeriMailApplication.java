package com.verimail.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class VeriMailApplication {

    public static void main(String[] args) {
        SpringApplication.run(VeriMailApplication.class, args);
    }
}
