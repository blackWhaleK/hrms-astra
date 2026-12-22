package com.company.hrms.astra.workspace.format;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.io.ScratchFile;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.nio.file.Path;

import static com.company.hrms.astra.workspace.format.DocumentPage.require;

/** 文件随机访问与有界临时缓存按请求隔离，避免将整个 PDF 装入堆中。 */
public final class PdfDocumentReader {
    private static final int MAX_PAGES = 20;
    private static final long MEMORY_BYTES = 8L << 20;
    private static final long STORAGE_BYTES = 64L << 20;

    public ObjectNode read(Path file, JsonNode args) throws IOException {
        int start = args.path("offset").asInt(1);
        int limit = args.path("limit").asInt(MAX_PAGES);
        long end = args.path("endPage").asLong((long) start + limit - 1);
        require(start > 0 && limit >= 1 && limit <= MAX_PAGES && end >= start && end - start < MAX_PAGES);
        var page = new DocumentPage(args);
        try (var doc = Loader.loadPDF(file.toFile(),
                () -> new ScratchFile(MemoryUsageSetting.setupMixed(MEMORY_BYTES, STORAGE_BYTES)))) {
            int total = doc.getNumberOfPages();
            var stripper = new PDFTextStripper();
            for (int i = start; i <= Math.min(total, end); i++) {
                stripper.setStartPage(i);
                stripper.setEndPage(i);
                page.add(i, JsonNodeFactory.instance.objectNode().put("page", i).put("text", stripper.getText(doc)));
            }
            return page.result(total);
        }
    }
}
