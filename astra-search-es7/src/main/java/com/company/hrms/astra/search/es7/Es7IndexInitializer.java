package com.company.hrms.astra.search.es7;

import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.mapping.DynamicMapping;
import co.elastic.clients.elasticsearch._types.mapping.Property;
import co.elastic.clients.elasticsearch.indices.ElasticsearchIndicesClient;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import org.springframework.data.elasticsearch.client.elc.ElasticsearchTemplate;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.company.hrms.astra.search.es7.Es7Fields.EMBEDDING;
import static com.company.hrms.astra.search.es7.Es7Requests.require;

final class Es7IndexInitializer {
    private static final List<String> ANALYZERS = List.of("ik_max_word", "smartcn", "standard");

    private final ElasticsearchTemplate template;
    private final Es7IndexSettings settings;

    Es7IndexInitializer(ElasticsearchTemplate template, Es7IndexSettings settings) {
        this.template = template;
        this.settings = settings;
    }

    String initialize() {
        return Es7Requests.call("initialize", () -> template.execute(client -> {
            require(client.info().version().number().startsWith("7."), "制度索引需要 Elasticsearch 7.x");
            return ensureIndex(client.indices());
        }));
    }

    private String ensureIndex(ElasticsearchIndicesClient indices) throws IOException {
        String name = settings.physicalIndex();
        boolean bound = hasValidAlias(indices);
        if (!bound && !indices.exists(request -> request.index(name)).value()) {
            createIndex(indices, detectAnalyzer(indices));
        }
        var mapping = indices.getMapping(request -> request.index(name)).get(name);
        require(mapping != null, "ES7 制度物理索引不存在");
        String analyzer = validateMapping(mapping.mappings().properties());
        if (!bound && !hasValidAlias(indices)) {
            // 修复已有索引的别名之前，先校验字段及向量维度，避免将在线流量导向错误映射。
            var reply = indices.putAlias(request -> request.index(name).name(settings.alias()).isWriteIndex(true));
            require(reply.acknowledged() && hasValidAlias(indices), "ES7 未确认写别名");
        }
        return analyzer;
    }

    private boolean hasValidAlias(ElasticsearchIndicesClient indices) throws IOException {
        String alias = settings.alias();
        if (!indices.existsAlias(request -> request.name(alias)).value()) {
            return false;
        }
        var targets = indices.getAlias(request -> request.name(alias)).result();
        var target = targets.get(settings.physicalIndex());
        require(targets.size() == 1 && target != null, "ES7 制度别名须指向预期的唯一物理索引");
        var config = target.aliases().get(alias);
        require(config != null && !Boolean.FALSE.equals(config.isWriteIndex()), "ES7 制度写别名不可用");
        return true;
    }

    private void createIndex(ElasticsearchIndicesClient indices, String analyzer) throws IOException {
        var properties = new LinkedHashMap<String, Property>();
        Es7Fields.KEYWORDS.forEach(field -> properties.put(field, Property.of(p -> p.keyword(k -> k))));
        Es7Fields.TEXTS.forEach(field -> properties.put(field, Property.of(p -> p.text(t -> t.analyzer(analyzer)))));
        properties.put(EMBEDDING, Property.of(p -> p.denseVector(v -> v.dims(settings.dimensions()))));
        try {
            var reply = indices.create(request -> request.index(settings.physicalIndex())
                    .mappings(m -> m.dynamic(DynamicMapping.Strict).properties(properties))
                    .aliases(settings.alias(), a -> a.isWriteIndex(true)));
            require(reply.acknowledged(), "ES7 未确认制度索引创建");
        } catch (ElasticsearchException failure) {
            // 仅接受其他副本同时建成的索引，调用方还会复核实际映射与别名。
            if (!"resource_already_exists_exception".equals(failure.error().type())) {
                throw failure;
            }
        }
    }

    private String detectAnalyzer(ElasticsearchIndicesClient indices) throws IOException {
        for (String analyzer : ANALYZERS) {
            try {
                indices.analyze(request -> request.analyzer(analyzer).text("人力资源制度"));
                return analyzer;
            } catch (ElasticsearchException failure) {
                var error = failure.error();
                String reason = error.reason();
                if (failure.status() != 400 || !"illegal_argument_exception".equals(error.type())
                        || reason == null || !reason.contains("analyzer [" + analyzer + "]")) {
                    throw failure;
                }
            }
        }
        throw new AstraException(ErrorCode.E_SEAM_MISSING, "ES7 未找到可用分词器");
    }

    private String validateMapping(Map<String, Property> fields) {
        var embedding = fields.get(EMBEDDING);
        require(embedding != null && embedding.isDenseVector()
                        && Integer.valueOf(settings.dimensions()).equals(embedding.denseVector().dims()),
                "ES7 制度索引的向量映射与配置不匹配");
        var title = fields.get(Es7Fields.DOC_TITLE);
        require(title != null && title.isText() && title.text().analyzer() != null, "ES7 制度标题映射无效");
        String analyzer = title.text().analyzer();
        require(ANALYZERS.contains(analyzer), "ES7 制度索引的分词配置无效");
        for (String field : Es7Fields.TEXTS) {
            var property = fields.get(field);
            require(property != null && property.isText() && analyzer.equals(property.text().analyzer()),
                    "ES7 制度索引的文本映射不匹配");
        }
        for (String field : Es7Fields.KEYWORDS) {
            require(fields.containsKey(field) && fields.get(field).isKeyword(), "ES7 制度筛选字段映射不匹配");
        }
        return analyzer;
    }
}
