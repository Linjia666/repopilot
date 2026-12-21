package com.lin.repopilot;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
@MapperScan("com.lin.repopilot.mapper")
public class RepoPilotApplication {

    public static void main(String[] args) {
        SpringApplication.run(RepoPilotApplication.class, args);
    }
}
