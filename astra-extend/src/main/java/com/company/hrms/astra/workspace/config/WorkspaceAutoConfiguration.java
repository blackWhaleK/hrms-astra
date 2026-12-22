package com.company.hrms.astra.workspace.config;

import com.company.hrms.astra.hr.config.HrRuntimeAutoConfiguration;
import com.company.hrms.astra.workspace.plugin.WorkspaceCommonPlugin;
import com.company.hrms.astra.workspace.plugin.WorkspaceFilesPlugin;
import com.company.hrms.astra.workspace.sandbox.UserSandbox;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/** 在场景目录冻结前注册两套独立插件，启动时不访问用户目录。 */
@AutoConfiguration(before = HrRuntimeAutoConfiguration.class)
@EnableConfigurationProperties(WorkspaceProperties.class)
public class WorkspaceAutoConfiguration {
    @Bean
    UserSandbox userSandbox(WorkspaceProperties properties) {
        return new UserSandbox(properties);
    }

    @Bean
    WorkspaceFilesPlugin workspaceFilesPlugin(UserSandbox sandbox) {
        return new WorkspaceFilesPlugin(sandbox);
    }

    @Bean
    WorkspaceCommonPlugin workspaceCommonPlugin() {
        return new WorkspaceCommonPlugin();
    }
}
