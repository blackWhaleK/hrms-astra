package com.company.hrms.astra.workspace.format;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.io.IOException;
import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BiConsumer;

import static com.company.hrms.astra.workspace.format.DocumentPage.require;

/** 流式解析 UTF-8 CSV 的逻辑记录，保留引号内的逗号、双引号与换行。 */
final class CsvRows {
    private static final int MAX_COLUMNS = 16384;
    private CsvRows() {}

    static void scan(Path file, BiConsumer<Integer, ArrayNode> consumer) throws IOException {
        try (var reader = Files.newBufferedReader(file)) {
            int c = reader.read();
            if (c == '\ufeff') {
                c = reader.read();
            }
            int number = 0;
            while (c >= 0) {
                var row = JsonNodeFactory.instance.arrayNode();
                do {
                    require(row.size() < MAX_COLUMNS);
                    var value = new StringBuilder();
                    c = field(reader, c, value);
                    row.add(value.toString());
                    if (c != ',') {
                        break;
                    }
                    c = reader.read();
                } while (true);
                consumer.accept(++number, row);
                boolean cr = c == '\r';
                c = reader.read();
                if (cr && c == '\n') {
                    c = reader.read();
                }
            }
        }
    }

    private static int field(BufferedReader reader, int c, StringBuilder value) throws IOException {
        if (c != '"') {
            while (c >= 0 && c != ',' && c != '\r' && c != '\n') {
                require(c != '"');
                value.append((char) c);
                c = reader.read();
            }
            return c;
        }
        while (true) {
            c = reader.read();
            require(c >= 0);
            if (c == '"') {
                c = reader.read();
                if (c != '"') {
                    require(c < 0 || c == ',' || c == '\r' || c == '\n');
                    return c;
                }
            }
            value.append((char) c);
        }
    }
}
