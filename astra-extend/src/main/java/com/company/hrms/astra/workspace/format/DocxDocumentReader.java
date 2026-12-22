package com.company.hrms.astra.workspace.format;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;

/** 无状态 Word 读取器，按正文原有顺序展开段落和表格行。 */
public final class DocxDocumentReader {
    public ObjectNode read(Path file, JsonNode args) throws IOException {
        OfficeArchive.check(file);
        var page = new DocumentPage(args);
        int block = 0;
        try (var in = Files.newInputStream(file); var doc = new XWPFDocument(in)) {
            for (var element : doc.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    page.add(++block, JsonNodeFactory.instance.textNode(paragraph.getText()));
                } else if (element instanceof XWPFTable table) {
                    for (var row : table.getRows()) {
                        String text = row.getTableCells().stream().map(cell -> cell.getText().replace("|", "\\|"))
                                .collect(Collectors.joining(" | ", "| ", " |"));
                        page.add(++block, JsonNodeFactory.instance.textNode(text));
                    }
                }
            }
        }
        return page.result(block);
    }
}
