package com.qiming.ai;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@MapperScan("com.qiming.ai.mapper")
public class QimingApplication {

    public static void main(String[] args) {
        SpringApplication.run(QimingApplication.class, args);
    }
}
