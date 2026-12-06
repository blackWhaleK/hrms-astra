package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.spi.SpiChecks;

import java.util.regex.Pattern;

/** ES7 制度切块索引的不可变配置，便于生产与测试使用各自的别名。 */
public record Es7IndexSettings(String alias, int dimensions) {
    public static final String DEFAULT_ALIAS = "astra_policy_chunks";
    private static final int MAX_DIMENSIONS = 2048;
    private static final String INDEX_VERSION_SUFFIX = "_v1";
    private static final Pattern SAFE_ALIAS = Pattern.compile("[a-z0-9][a-z0-9._-]{0,251}");

    public Es7IndexSettings {
        SpiChecks.require(alias != null && SAFE_ALIAS.matcher(alias).matches(), "es7.alias");
        SpiChecks.require(dimensions > 0 && dimensions <= MAX_DIMENSIONS, "es7.dimensions");
    }

    public String physicalIndex() {
        return alias + INDEX_VERSION_SUFFIX;
    }
}
