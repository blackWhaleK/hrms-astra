package com.company.hrms.astra.workspace.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;

/** 工作区共享的不可变存储限制，文件工具和上传端口使用同一套字节口径。 */
@ConfigurationProperties("astra.workspace")
public record WorkspaceProperties(@DefaultValue("./data/workspace") Path root,
                                  @DefaultValue("20971520") long maxUploadBytes,
                                  @DefaultValue("10485760") long maxWriteBytes,
                                  @DefaultValue("1073741824") long userQuotaBytes,
                                  @DefaultValue("7") int trashRetentionDays) {
    public WorkspaceProperties {
        if (root == null || maxUploadBytes <= 0 || maxWriteBytes <= 0 || userQuotaBytes <= 0 || trashRetentionDays <= 0) {
            throw new IllegalArgumentException("工作区配置无效");
        }
        root = root.toAbsolutePath().normalize();
    }
}
