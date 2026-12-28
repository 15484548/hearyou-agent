package com.hearyou;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class HearYouApplication {
    public static void main(String[] args) {
        SpringApplication.run(HearYouApplication.class, args);
    }
}
