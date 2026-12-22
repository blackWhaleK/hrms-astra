package com.company.hrms.astra.workspace.format;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static com.company.hrms.astra.workspace.format.DocumentPage.require;

/** 无状态 UTF-8 编解码器，文本编辑始终基于原始行尾，JSON 在落盘前完整校验。 */
public final class TextDocumentCodec {
    public static final Set<String> TYPES = Set.of("txt", "csv", "md", "json");
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    public ObjectNode read(Path file, JsonNode args) throws IOException {
        var page = new DocumentPage(args);
        try (var reader = Files.newBufferedReader(file, UTF_8)) {
            int line = 0;
            String text;
            while ((text = reader.readLine()) != null) {
                checkText(text);
                page.add(++line, JsonNodeFactory.instance.objectNode().put("line", line).put("text", text));
            }
        }
        return page.result(0);
    }

    public void edit(Path file, JsonNode args, String type, OutputStream out) throws IOException {
        require(TYPES.contains(type) && args.path("newString").isTextual());
        String text = Files.readString(file, UTF_8);
        String old = args.path("oldString").asText("");
        int start = text.indexOf(old);
        require(!old.isEmpty() && start >= 0 && (args.path("replaceAll").asBoolean()
                || text.indexOf(old, start + 1) < 0));
        String replacement = args.get("newString").textValue();
        // 流式写出替换，避免短匹配与大替代串产生超出配额的中间字符串。
        int cursor = 0;
        var writer = new java.io.OutputStreamWriter(out, UTF_8);
        checkText(replacement);
        checkText(text);
        while (start >= 0) {
            writer.write(text, cursor, start - cursor);
            writer.write(replacement);
            cursor = start + old.length();
            start = text.indexOf(old, cursor);
        }
        writer.write(text, cursor, text.length() - cursor);
        writer.flush();
    }

    public void write(String type, String text, OutputStream out) throws IOException {
        require(TYPES.contains(type) && text != null);
        checkText(text);
        if ("json".equals(type)) {
            require(!JSON.readTree(text).isMissingNode());
        }
        out.write(text.getBytes(UTF_8));
    }

    private static void checkText(String value) {
        require(value.chars().noneMatch(c -> c < 32 && c != '\t' && c != '\r' && c != '\n'));
    }
}
