package com.company.hrms.astra.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.elasticsearch.ElasticsearchClientAutoConfiguration;
import org.springframework.boot.autoconfigure.elasticsearch.ElasticsearchRestClientAutoConfiguration;

/** 唯一的可执行服务入口，ES7 由独立的 REST 适配器接入。 */
@SpringBootApplication(exclude = {ElasticsearchClientAutoConfiguration.class, ElasticsearchRestClientAutoConfiguration.class})
public class AstraServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(AstraServerApplication.class, args);
    }
}
