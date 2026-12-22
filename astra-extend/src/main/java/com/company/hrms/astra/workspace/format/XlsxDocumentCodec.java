package com.company.hrms.astra.workspace.format;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.poi.openxml4j.exceptions.OpenXML4JException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.SharedStrings;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import javax.xml.stream.*;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BiConsumer;

import static com.company.hrms.astra.workspace.format.DocumentPage.require;

/** 按流读取单个 Sheet 的行，生成时只接受结构化数据。每个请求独占 POI 对象。 */
public final class XlsxDocumentCodec {
    private static final int MAX_COLUMNS = 16384;
    private static final int MAX_WIDTH = 255;
    private static final int WIDTH_UNIT = 256;
    private static final int MAX_CELLS = 500_000;
    private static final int MAX_SHEETS = 64;
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    public ObjectNode read(Path file, JsonNode args) throws IOException {
        var page = new DocumentPage(args);
        var names = scan(file, args.path("sheet").textValue(), page::add);
        var result = page.result(0).put("sheet", args.path("sheet").asText(names.get(0)));
        names.forEach(result.putArray("sheets")::add);
        return result;
    }

    public List<String> scan(Path file, String sheet, BiConsumer<Integer, ArrayNode> rows) throws IOException {
        OfficeArchive.check(file);
        try (var pkg = OPCPackage.open(file.toFile(), PackageAccess.READ)) {
            var reader = new XSSFReader(pkg, true);
            var strings = reader.getSharedStringsTable();
            var sheets = reader.getSheetIterator();
            var names = new ArrayList<String>();
            while (sheets.hasNext()) {
                try (var in = sheets.next()) {
                    String name = sheets.getSheetName();
                    names.add(name);
                    if (sheet == null ? names.size() == 1 : name.equals(sheet)) {
                        var factory = XMLInputFactory.newFactory();
                        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
                        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
                        var xml = factory.createXMLStreamReader(in);
                        try {
                            readRows(xml, strings, rows);
                        } finally {
                            xml.close();
                        }
                    }
                }
            }
            require(!names.isEmpty() && (sheet == null || names.contains(sheet)));
            return names;
        } catch (OpenXML4JException | XMLStreamException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "电子表格损坏", Map.of(), cause);
        }
    }

    private static void readRows(XMLStreamReader xml, SharedStrings strings, BiConsumer<Integer, ArrayNode> rows)
            throws XMLStreamException {
        int index = 0;
        ArrayNode row = null;
        while (xml.hasNext()) {
            int event = xml.next();
            if (event == XMLStreamConstants.END_ELEMENT && xml.getLocalName().equals("row")) {
                rows.accept(index, row);
                row = null;
            } else if (event == XMLStreamConstants.START_ELEMENT && xml.getLocalName().equals("row")) {
                String number = xml.getAttributeValue(null, "r");
                int next = number == null ? index + 1 : Integer.parseInt(number);
                require(next > index);
                index = next;
                row = NODES.arrayNode();
            } else if (event == XMLStreamConstants.START_ELEMENT && xml.getLocalName().equals("c") && row != null) {
                String ref = xml.getAttributeValue(null, "r");
                int col = ref == null ? row.size() : new CellReference(ref).getCol();
                require(col >= row.size() && col < MAX_COLUMNS);
                while (row.size() < col) {
                    row.addNull();
                }
                row.add(readCell(xml, strings));
            }
        }
    }

    private static JsonNode readCell(XMLStreamReader xml, SharedStrings strings) throws XMLStreamException {
        String type = xml.getAttributeValue(null, "t");
        String formula = null;
        var raw = new StringBuilder();
        while (xml.hasNext()) {
            int event = xml.next();
            if (event == XMLStreamConstants.END_ELEMENT && xml.getLocalName().equals("c")) {
                break;
            }
            if (event == XMLStreamConstants.START_ELEMENT) {
                switch (xml.getLocalName()) {
                    case "v", "t" -> raw.append(xml.getElementText());
                    case "f" -> formula = xml.getElementText();
                    default -> { }
                }
            }
        }
        JsonNode value = NODES.nullNode();
        if (!raw.isEmpty()) {
            String text = raw.toString();
            value = switch (type == null ? "n" : type) {
                case "s" -> NODES.textNode(strings.getItemAt(Integer.parseInt(text)).getString());
                case "b" -> NODES.booleanNode("1".equals(text));
                case "n" -> NODES.numberNode(new java.math.BigDecimal(text));
                default -> NODES.textNode(text);
            };
        }
        return formula == null ? value : NODES.objectNode().put("formula", formula).set("value", value);
    }

    public void write(JsonNode sheets, OutputStream out) throws IOException {
        require(sheets.isArray() && !sheets.isEmpty() && sheets.size() <= MAX_SHEETS);
        try (var book = new XSSFWorkbook()) {
            var bold = book.createFont();
            bold.setBold(true);
            var header = book.createCellStyle();
            header.setFont(bold);
            long cells = 0;
            for (var spec : sheets) {
                require(spec.path("rows").isArray() && spec.path("name").isTextual());
                cells += spec.path("columns").size() + spec.path("formulas").size();
                for (var row : spec.get("rows")) {
                    require(row.isArray());
                    cells += Math.max(1, row.size());
                }
                require(cells <= MAX_CELLS);
                writeSheet(book.createSheet(spec.get("name").asText()), spec, header);
            }
            book.setForceFormulaRecalculation(true);
            book.write(out);
        }
    }

    private static void writeSheet(Sheet sheet, JsonNode spec, CellStyle header) {
        int index = 0;
        if (spec.has("columns")) {
            writeRow(sheet.createRow(index++), spec.get("columns"), header);
        }
        for (var row : spec.get("rows")) {
            writeRow(sheet.createRow(index++), row, null);
        }
        if (spec.path("freezeHeader").asBoolean()) {
            sheet.createFreezePane(0, 1);
        }
        if (spec.path("autoFilter").asBoolean()) {
            require(!spec.path("columns").isEmpty());
            sheet.setAutoFilter(new CellRangeAddress(0, index - 1, 0, spec.get("columns").size() - 1));
        }
        int col = 0;
        for (var width : spec.path("columnWidths")) {
            require(width.isInt() && width.intValue() > 0 && width.intValue() <= MAX_WIDTH);
            sheet.setColumnWidth(col++, width.intValue() * WIDTH_UNIT);
        }
        spec.path("formulas").properties().forEach(entry -> {
            require(entry.getKey().matches("[A-Z]{1,3}[1-9][0-9]{0,6}"));
            var address = new CellReference(entry.getKey());
            String expression = entry.getValue().asText();
            // 禁止外部工作簿引用、DDE 和联网公式；普通字符串永远写成文本单元格。
            require(!expression.isBlank() && !expression.matches("(?is).*(?:[\\[\\]|]|WEBSERVICE|HYPERLINK|IMAGE\\s*\\().*"));
            Row row = sheet.getRow(address.getRow());
            if (row == null) {
                row = sheet.createRow(address.getRow());
            }
            row.getCell(address.getCol(), Row.MissingCellPolicy.CREATE_NULL_AS_BLANK).setCellFormula(expression);
        });
    }

    private static void writeRow(Row row, JsonNode values, CellStyle header) {
        require(values.isArray() && values.size() <= MAX_COLUMNS);
        for (var value : values) {
            require(value.isValueNode());
            var cell = row.createCell(Math.max(0, row.getLastCellNum()));
            if (header != null) {
                cell.setCellStyle(header);
            }
            if (value.isNumber()) {
                cell.setCellValue(value.doubleValue());
            } else if (value.isBoolean()) {
                cell.setCellValue(value.booleanValue());
            } else if (!value.isNull()) {
                cell.setCellValue(value.asText());
            }
        }
    }
}
