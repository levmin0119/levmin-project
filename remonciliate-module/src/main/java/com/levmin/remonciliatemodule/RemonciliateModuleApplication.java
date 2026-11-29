package com.levmin.remonciliatemodule;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@MapperScan("com.levmin.remonciliatemodule.mapper")
public class RemonciliateModuleApplication {

    public static void main(String[] args) {
        SpringApplication.run(RemonciliateModuleApplication.class, args);
    }

}
