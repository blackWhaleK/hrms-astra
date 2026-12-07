package com.company.hrms.astra.hr;

import com.company.hrms.astra.hr.plugin.HrPolicyPlugin;
import com.company.hrms.astra.hr.policy.PolicyChunker;
import com.company.hrms.astra.hr.policy.PolicyIndexSynchronizer;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.search.es7.PolicyDocument;
import com.company.hrms.astra.search.es7.PolicySearchRequest;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.store.pg.PgPolicyDocuments;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PolicySynchronizationTest {
    @Test
    void chunksLongMarkdownAtBoundariesWithStableIdsAndFullHeadingPaths() {
        var doc = new PolicyDocument("test", "测试制度", "leave", PolicyDocument.Visibility.ALL, "v1");
        String section = "长段落内容包括假期申请与审批流程。".repeat(85);
        String markdown = "# 办事指南\n\n### 休假申请\n\n" + section + "\n\n" + section;
        var chunker = new PolicyChunker();
        var chunks = chunker.split(doc, markdown);
        assertThat(chunks).hasSizeGreaterThan(2).allSatisfy(chunk -> {
            assertThat(chunk.sectionPath()).isEqualTo("办事指南 / 休假申请");
            assertThat(chunk.content().codePointCount(0, chunk.content().length()))
                    .isLessThanOrEqualTo(PolicyChunker.MAX_CHUNK_CHARACTERS);
        });
        assertThat(chunker.split(doc, markdown)).isEqualTo(chunks);
    }

    @Test
    void seedsEightDocumentsAndSearchesOnlyTheActorsAllowedVisibility() {
        try (var database = new HrTestDatabase(); var context = database.open(); var index = new HrTestIndex()) {
            var service = index.service();
            var sync = new PolicyIndexSynchronizer(context.getBean(PgPolicyDocuments.class), service);
            sync.initializeMockPolicies();
            long chunks = index.count();
            assertThat(chunks).isGreaterThanOrEqualTo(8);
            sync.initializeMockPolicies();
            assertThat(index.count()).isEqualTo(chunks);
            var jdbc = JdbcClient.create(context.getBean(DataSource.class));
            assertThat(jdbc.sql("SELECT COUNT(*) FROM policy_documents WHERE index_status = 'INDEXED'")
                    .query(Integer.class).single()).isEqualTo(8);

            var tool = new HrPolicyPlugin(service, context.getBean(PgPolicyDocuments.class)).tools().get(0);
            var args = JsonNodeFactory.instance.objectNode().put("query", "编制报表").put("category", "organization");
            var employee = new Actor("RL000009", "员工", "D01", "部门", List.of("EMPLOYEE"));
            var hr = new Actor("RL000007", "人力资源伙伴", "D02", "部门", List.of("HRBP"));
            assertThat(tool.handler().execute(new ToolInvocation("s", employee, "a", args, null)).summaryText())
                    .isEqualTo("[]");
            assertThat(tool.handler().execute(new ToolInvocation("s", hr, "b", args, null)).summaryText())
                    .contains("编制报表口径", "section_path");

            jdbc.sql("""
                    UPDATE policy_documents SET index_status = 'PENDING', version = 'v2',
                        raw_content = '# 编制报表口径' || CHR(10) || '以新版本口径为准。'
                    WHERE doc_id = 'mock-headcount'
                    """).update();
            assertThat(service.search(new PolicySearchRequest(hr, "编制报表", Set.of("organization")))).isNotEmpty();
            assertThat(tool.handler().execute(new ToolInvocation("s", hr, "c", args, null)).summaryText())
                    .isEqualTo("[]");
            sync.synchronizePending();
            var hits = service.search(new PolicySearchRequest(hr, "编制报表", Set.of("organization")));
            assertThat(hits).hasSize(1);
            assertThat(hits.get(0).chunk().document().version()).isEqualTo("v2");
        }
    }
}
