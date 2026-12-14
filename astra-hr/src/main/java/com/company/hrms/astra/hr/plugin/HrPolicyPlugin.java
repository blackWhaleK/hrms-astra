package com.company.hrms.astra.hr.plugin;

import com.company.hrms.astra.search.es7.Es7PolicySearchService;
import com.company.hrms.astra.search.es7.PolicySearchRequest;
import com.company.hrms.astra.search.es7.PolicySearchHit;
import com.company.hrms.astra.search.es7.PolicyDocument;
import com.company.hrms.astra.store.db.DbPolicyDocuments;
import com.company.hrms.astra.store.db.mapper.PolicyDocumentMapper.IndexedVersion;
import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.HashSet;

import static com.company.hrms.astra.hr.plugin.HrReadTools.*;

/** 制度查询插件，使用可信身份检索 ES7 制度并保留引用，实例可共享。 */
public final class HrPolicyPlugin implements AstraPlugin {
    private final List<ToolDef> tools;

    public HrPolicyPlugin(Es7PolicySearchService policies) {
        this(policies, null);
    }

    public HrPolicyPlugin(Es7PolicySearchService policies, DbPolicyDocuments documents) {
        Objects.requireNonNull(policies);
        var definition = requiring(schema("hr_policy_search", "按关键词查询公司 HR 制度并返回出处",
                QUERY, CATEGORY), QUERY);
        tools = List.of(define(definition, Sensitivity.L1, EVERY_ROLE, invocation -> {
            var arguments = invocation.arguments();
            String category = arguments.path(CATEGORY).textValue();
            var request = new PolicySearchRequest(invocation.actor(), arguments.path(QUERY).textValue(),
                    category == null ? Set.of() : Set.of(category));
            var response = JsonNodeFactory.instance.arrayNode();
            for (var hit : currentHits(policies.search(request), documents)) {
                var chunk = hit.chunk();
                var document = chunk.document();
                response.addObject().put("doc_id", document.docId()).put("title", document.title())
                        .put("category", document.category()).put("version", document.version())
                        .put("section_path", chunk.sectionPath()).put("content", chunk.content());
            }
            return result(response);
        }));
    }

    private static List<PolicySearchHit> currentHits(List<PolicySearchHit> hits, DbPolicyDocuments documents) {
        if (documents == null) {
            return hits;
        }
        var ids = hits.stream().map(hit -> hit.chunk().document().docId()).distinct().toList();
        var current = new HashSet<>(documents.indexedVersions(ids));
        // ES 先裁剪角色。GaussDB 再校验命中的确切版本与可见级别，拒绝仍留在旧索引中的正文。
        return hits.stream().filter(hit -> isCurrent(hit.chunk().document(), current)).toList();
    }

    private static boolean isCurrent(PolicyDocument doc, Set<IndexedVersion> current) {
        return current.contains(new IndexedVersion(doc.docId(), doc.version(), doc.visibility().name()));
    }

    @Override public String pluginId() { return "hrms.policy"; }
    @Override public String version() { return "1.0.0"; }
    @Override public String name() { return "HR 制度检索"; }
    @Override public String description() { return "查询可见的公司制度并提供出处"; }
    @Override public List<ToolDef> tools() { return tools; }
}
