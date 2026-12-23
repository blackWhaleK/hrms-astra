package com.company.hrms.astra.workspace.format;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.workspace.effect.LocalEffectLedger;
import com.company.hrms.astra.workspace.sandbox.UserSandbox;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** 工具与 REST 共用的无状态文档目录及分页读取入口，所有可见路径均由本人沙箱解析。 */
public final class WorkspaceDocuments {
    private static final Map<String, String> MIME = Map.of("txt", "text/plain", "md", "text/markdown",
            "csv", "text/csv", "json", "application/json", "pdf", "application/pdf",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private static final String PDF_HEADER = "%PDF-";
    private static final String ZIP_HEADER = "PK\003\004";
    private static final int DEFAULT_DEPTH = 5;
    private static final int DEFAULT_LIMIT = 100;

    private WorkspaceDocuments() {}

    public static String mimeType(Path file) {
        return MIME.get(LocalEffectLedger.extension(file));
    }

    public static ObjectNode listFiles(UserSandbox.Home home, JsonNode args) throws IOException {
        int depth = args.path("recursive").asBoolean() ? args.path("maxDepth").asInt(DEFAULT_DEPTH) : 1;
        int limit = args.path("limit").asInt(DEFAULT_LIMIT);
        return listing(home, args.path("path").asText(""), depth, limit);
    }

    public static ObjectNode listing(UserSandbox.Home home, String directory, int depth, int limit) throws IOException {
        var result = JsonNodeFactory.instance.objectNode().put("usedBytes", home.usedBytes())
                .put("quotaBytes", home.limits().userQuotaBytes());
        var items = result.putArray("items");
        for (var path : home.visible(directory, depth)) {
            if (items.size() >= limit) {
                break;
            }
            boolean dir = Files.isDirectory(path, NOFOLLOW_LINKS);
            items.addObject().put("path", home.relative(path)).put("kind", dir ? "dir" : "file")
                    .put("sizeBytes", dir ? 0 : Files.size(path))
                    .put("updatedAt", Files.getLastModifiedTime(path, NOFOLLOW_LINKS).toInstant().toString());
        }
        return result;
    }

    public static Path file(UserSandbox.Home home, JsonNode args) throws IOException {
        return file(home, args.path("path").asText());
    }

    public static Path file(UserSandbox.Home home, String path) throws IOException {
        var file = home.resolve(path);
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) {
            throw new AstraException(ErrorCode.E_RELATION, "文件不存在");
        }
        if (Files.size(file) > home.limits().maxUploadBytes()) {
            throw new AstraException(ErrorCode.E_QUOTA, "超出文档读取上限");
        }
        return file;
    }

    public static ObjectNode read(UserSandbox.Home home, JsonNode args) throws IOException {
        Path file = file(home, args);
        String type = LocalEffectLedger.extension(file);
        return decode(file, type, args).put("path", home.relative(file)).put("format", type);
    }

    /** CSV 表格预览按逻辑记录分页，避免引号内换行被截到下一页。普通 file_read 仍按文本行读取。 */
    public static ObjectNode preview(UserSandbox.Home home, JsonNode args) throws IOException {
        if (!"CSV".equals(args.path("sheet").textValue())) {
            return read(home, args);
        }
        Path file = file(home, args);
        if (!"csv".equals(LocalEffectLedger.extension(file))) {
            return read(home, args);
        }
        var page = new DocumentPage(args);
        CsvRows.scan(file, page::add);
        var result = page.result(0).put("path", home.relative(file)).put("format", "csv").put("sheet", "CSV");
        result.putArray("sheets").add("CSV");
        return result;
    }

    public static void validateUpload(Path temporary, String type) throws IOException {
        // 两种 Office 格式共享 ZIP 魔数，还要由对应读取器核验包结构和防炸弹阈值。
        String header;
        try (var input = Files.newInputStream(temporary, NOFOLLOW_LINKS)) {
            header = new String(input.readNBytes(PDF_HEADER.length()), java.nio.charset.StandardCharsets.ISO_8859_1);
        }
        if (TextDocumentCodec.TYPES.contains(type)) {
            DocumentPage.require(!header.equals(PDF_HEADER));
            TextDocumentCodec.validateUpload(temporary, type);
            return;
        }
        if ("pdf".equals(type)) {
            DocumentPage.require(header.equals(PDF_HEADER));
        } else {
            DocumentPage.require(header.startsWith(ZIP_HEADER));
        }
        decode(temporary, type, JsonNodeFactory.instance.objectNode().put("limit", 1));
    }

    private static ObjectNode decode(Path file, String type, JsonNode args) {
        try {
            return switch (type) {
                case "xlsx" -> new XlsxDocumentCodec().read(file, args);
                case "pdf" -> new PdfDocumentReader().read(file, args);
                case "docx" -> new DocxDocumentReader().read(file, args);
                default -> new TextDocumentCodec().read(file, args);
            };
        } catch (AstraException failure) {
            throw failure;
        } catch (IOException | RuntimeException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "文档格式无效", Map.of(), cause);
        }
    }
}
