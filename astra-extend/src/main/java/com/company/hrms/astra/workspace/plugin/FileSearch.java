package com.company.hrms.astra.workspace.plugin;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.workspace.effect.LocalEffectLedger;
import com.company.hrms.astra.workspace.format.TextDocumentCodec;
import com.company.hrms.astra.workspace.sandbox.UserSandbox.Home;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.company.hrms.astra.workspace.plugin.WorkspaceTools.JSON;

/** 单次检索的预算与命中。正则直接在读取字符时检查截止时间，超时后不遗留后台任务。 */
final class FileSearch {
    private static final int MAX_FILES = 200;
    private static final long MAX_BYTES = 50L << 20;
    private static final int MAX_PATTERN = 256;
    private static final int MAX_STEPS = 500_000;
    private static final int CONTEXT = 100;
    private static final int SAMPLE = 20;
    private static final long TIMEOUT = TimeUnit.MILLISECONDS.toNanos(50);
    private final WorkspaceFilesPlugin files;
    private final ArrayNode hits = JSON.createArrayNode();
    private String query;
    private Pattern pattern;
    private int limit;

    FileSearch(WorkspaceFilesPlugin files) {
        this.files = files;
    }

    ObjectNode search(Home home, JsonNode args) throws IOException {
        query = args.path("query").asText("");
        limit = args.path("limit").asInt(SAMPLE);
        String glob = args.path("glob").asText("");
        if (query.length() > MAX_PATTERN || glob.length() > MAX_PATTERN || query.isEmpty() && glob.isEmpty()) {
            throw invalid();
        }
        if (args.path("regex").asBoolean()) {
            pattern = Pattern.compile(query);
        }
        Pattern names = glob.isEmpty() ? null : globPattern(glob);
        int scanned = 0;
        long bytes = 0;
        for (Path path : home.visible(args.path("path").asText(""), Integer.MAX_VALUE)) {
            if (hits.size() >= limit || scanned == MAX_FILES) {
                break;
            }
            String name = home.relative(path);
            String match = glob.contains("/") ? name : path.getFileName().toString();
            if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || names != null && !names.matcher(new Bounded(match)).matches()) {
                continue;
            }
            scanned++;
            if (query.isEmpty()) {
                hits.addObject().put("path", name);
                continue;
            }
            bytes += Files.size(path);
            if (bytes > MAX_BYTES) {
                break;
            }
            if (TextDocumentCodec.TYPES.contains(LocalEffectLedger.extension(path))) {
                searchText(path, name);
            } else {
                sample(home, name, null);
            }
        }
        return JSON.createObjectNode().put("scannedFiles", scanned).set("hits", hits);
    }

    private static Pattern globPattern(String glob) {
        var regex = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*' && i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                regex.append(".*");
                i++;
            } else if (c == '*') {
                regex.append("[^/]*");
            } else if (c == '?') {
                regex.append("[^/]");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString());
    }

    private void searchText(Path file, String name) throws IOException {
        try (var reader = Files.newBufferedReader(file)) {
            String line;
            int index = 0;
            while (hits.size() < limit && (line = reader.readLine()) != null) {
                match(name, "line", ++index, null, line);
            }
        }
    }

    private void sample(Home home, String name, String sheet) throws IOException {
        var args = JSON.createObjectNode().put("path", name).put("limit", SAMPLE);
        if (sheet != null) {
            args.put("sheet", sheet);
        }
        var page = files.read(home, args);
        int index = 0;
        for (var item : page.path("content")) {
            String field = switch (page.path("format").asText()) {
                case "pdf" -> "page";
                case "xlsx" -> "row";
                default -> "block";
            };
            String value = item.isArray() ? item.toString() : item.asText();
            if (item.isObject()) {
                value = item.path("text").asText();
            }
            match(name, field, ++index, page.path("sheet").textValue(), value);
            if (hits.size() >= limit) {
                return;
            }
        }
        if (sheet == null) {
            var sheets = page.path("sheets");
            for (int i = 1; i < Math.min(SAMPLE, sheets.size()) && hits.size() < limit; i++) {
                sample(home, name, sheets.get(i).asText());
            }
        }
    }

    private void match(String name, String field, int line, String sheet, String text) {
        int index;
        if (pattern == null) {
            index = text.toLowerCase(Locale.ROOT).indexOf(query.toLowerCase(Locale.ROOT));
        } else {
            try {
                var matcher = pattern.matcher(new Bounded(text));
                index = matcher.find() ? matcher.start() : -1;
            } catch (StackOverflowError cause) {
                throw new AstraException(ErrorCode.E_RELATION, "正则嵌套过深", java.util.Map.of(), cause);
            }
        }
        if (index >= 0) {
            int start = Math.min(text.length(), Math.max(0, index - CONTEXT));
            var hit = hits.addObject().put("path", name).put(field, line)
                    .put("snippet", text.substring(start, Math.min(text.length(), index + CONTEXT)));
            if (sheet != null) {
                hit.put("sheet", sheet);
            }
        }
    }

    private static AstraException invalid() {
        return new AstraException(ErrorCode.E_RELATION, "检索条件无效或正则超过安全预算");
    }

    private static final class Bounded implements CharSequence {
        private final String text;
        private final long start = System.nanoTime();
        private int steps;

        Bounded(String text) {
            this.text = text;
        }

        public int length() { return text.length(); }

        public char charAt(int index) {
            if (++steps > MAX_STEPS || System.nanoTime() - start > TIMEOUT) {
                throw invalid();
            }
            return text.charAt(index);
        }

        public CharSequence subSequence(int start, int end) {
            return text.subSequence(start, end);
        }
    }
}
