package com.company.hrms.astra.ledger;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import java.util.ArrayList;
import java.util.List;

final class PolicyCitations {
    private static final String TOOL = "hr_policy_search";
    private static final String OPEN = "<untrusted_tool_data tool=\"" + TOOL + "\">\n";
    private static final String CLOSE = "\n</untrusted_tool_data>";
    private static final ObjectReader READER = new ObjectMapper()
            .reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private PolicyCitations() {
    }

    static List<Timeline.PolicyCitation> project(String toolName, String summary) {
        if (!TOOL.equals(toolName) || summary == null || !summary.startsWith(OPEN)) {
            return List.of();
        }
        int end = summary.indexOf(CLOSE, OPEN.length());
        if (end < 0) {
            return List.of();
        }
        // 只还原守卫写入的三种转义，保留文档本身包含的实体字面量及历史检索内容。
        String body = summary.substring(OPEN.length(), end)
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
        try {
            var hits = READER.readTree(body);
            if (!hits.isArray()) {
                return List.of();
            }
            var citations = new ArrayList<Timeline.PolicyCitation>();
            for (var hit : hits) {
                String title = hit.path("title").textValue();
                String section = hit.path("section_path").textValue();
                String version = hit.path("version").textValue();
                String content = hit.path("content").textValue();
                if (title != null && section != null && version != null && content != null) {
                    citations.add(new Timeline.PolicyCitation(title, section, version, content));
                }
            }
            return citations;
        } catch (JsonProcessingException invalidHistory) {
            // 历史摘要可能已按输出上限截断，原始文本仍可通过工具进度读取。
            return List.of();
        }
    }
}
