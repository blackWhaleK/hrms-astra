package com.company.hrms.astra.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Astra 服务启动入口，检索客户端由 Spring Boot 自动配置。 */
// 工具表需要按请求裁剪，禁止自动装配再注册全局工具和旁路传输端点。
@SpringBootApplication(excludeName = {
        "org.springframework.ai.mcp.server.common.autoconfigure.McpServerStatelessAutoConfiguration",
        "org.springframework.ai.mcp.server.common.autoconfigure.McpServerAutoConfiguration",
        "org.springframework.ai.mcp.server.autoconfigure.McpServerStatelessWebMvcAutoConfiguration",
        "org.springframework.ai.mcp.server.autoconfigure.McpServerSseWebMvcAutoConfiguration",
        "org.springframework.ai.mcp.server.autoconfigure.McpServerStreamableHttpWebMvcAutoConfiguration"
})
public class AstraServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(AstraServerApplication.class, args);
    }
}
