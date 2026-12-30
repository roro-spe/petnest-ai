package com.petnest.admin;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.petnest")
public class PetNestApplication {
    public static void main(String[] args) {
        SpringApplication.run(PetNestApplication.class, args);
    }
}
