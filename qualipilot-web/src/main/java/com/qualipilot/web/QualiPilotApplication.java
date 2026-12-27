package com.qualipilot.web;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * QualiPilot-Agent 主启动类
 */
@SpringBootApplication(scanBasePackages = "com.qualipilot")
@MapperScan("com.qualipilot.web.mapper")
public class QualiPilotApplication {

    public static void main(String[] args) {
        SpringApplication.run(QualiPilotApplication.class, args);
    }
}
