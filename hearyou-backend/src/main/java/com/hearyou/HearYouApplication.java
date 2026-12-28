package com.hearyou;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@MapperScan("com.hearyou.persistence.mapper")
public class HearYouApplication {
    public static void main(String[] args) {
        SpringApplication.run(HearYouApplication.class, args);
    }
}
