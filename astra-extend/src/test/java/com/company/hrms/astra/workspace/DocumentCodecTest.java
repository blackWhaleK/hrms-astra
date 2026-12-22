package com.company.hrms.astra.workspace;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.workspace.format.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.zip.*;

import static org.assertj.core.api.Assertions.*;

class DocumentCodecTest {
    @TempDir Path root;
    private final JsonMapper json = new JsonMapper();

    @Test
    void workbookHasHeadersColumnsFormulasAndPagedSheets() throws Exception {
        var path = root.resolve("test.xlsx");
        var codec = new XlsxDocumentCodec();
        try (var out = Files.newOutputStream(path)) {
            codec.write(json.readTree("""
                    [{"name":"摘要","columns":["姓名","金额"],"rows":[["甲",1.2],["乙",2.3]],
                      "columnWidths":[15,20],"freezeHeader":true,"autoFilter":true,"formulas":{"C2":"SUM(B2:B3)"}},
                     {"name":"详情","rows":[[true,null,"末列"]]}]
                    """), out);
        }
        try (var book = new XSSFWorkbook(path.toFile())) {
            var sheet = book.getSheetAt(0);
            assertThat(sheet.getColumnWidth(0)).isEqualTo(15 * 256);
            assertThat(sheet.getPaneInformation().isFreezePane()).isTrue();
            assertThat(sheet.getRow(0).getCell(0).getCellStyle().getFont().getBold()).isTrue();
            assertThat(sheet.getCTWorksheet().isSetAutoFilter()).isTrue();
        }
        var args = json.createObjectNode().put("offset", 2).put("limit", 1);
        var page = codec.read(path, args);
        assertThat(page.path("sheets")).hasSize(2);
        assertThat(page.path("nextOffset").asInt()).isEqualTo(3);
        assertThat(page.at("/content/0/0").asText()).isEqualTo("甲");
        assertThat(page.at("/content/0/2/formula").asText()).isEqualTo("SUM(B2:B3)");
        assertThat(codec.read(path, args.put("offset", 1).put("sheet","详情")).at("/content/0/2").asText()).isEqualTo("末列");
    }

    @Test
    void rejectsZipBombBeforeOfficeParsing() throws Exception {
        var path = root.resolve("bad.docx");
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new ZipEntry("word/document.xml"));
            out.write(new byte[1 << 20]);
        }
        assertThatThrownBy(() -> new DocxDocumentReader().read(path, json.createObjectNode()))
                .isInstanceOfSatisfying(AstraException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.E_RELATION);
                    assertThat(e.getCause()).hasMessageContaining("Zip bomb");
                });
    }

    @Test
    void pagesWordBlocksAndPdfText() throws Exception {
        var word = root.resolve("a.docx");
        try (var doc = new XWPFDocument(); var out = Files.newOutputStream(word)) {
            doc.createParagraph().createRun().setText("段落");
            doc.createTable(1, 2).getRow(0).getCell(0).setText("表格");
            doc.write(out);
        }
        var args = json.createObjectNode().put("offset", 2).put("limit", 1);
        assertThat(new DocxDocumentReader().read(word, args).at("/content/0").asText()).contains("| 表格 |");
        var pdf = root.resolve("a.pdf");
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            var page = new PDPage();
            doc.addPage(page);
            try (var content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(20, 100);
                content.showText("Page two");
                content.endText();
            }
            doc.save(pdf.toFile());
        }
        var result = new PdfDocumentReader().read(pdf, args);
        assertThat(result.at("/content/0/text").asText()).contains("Page two");
        assertThat(result.get("totalUnits").asInt()).isEqualTo(2);
        assertThatThrownBy(() -> new PdfDocumentReader().read(pdf, args.put("limit", 21))).isInstanceOf(AstraException.class);
    }
}
