package com.company.hrms.astra.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Astra 服务启动入口，检索客户端由 Spring Boot 自动配置。 */
@SpringBootApplication
public class AstraServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(AstraServerApplication.class, args);
    }
}
