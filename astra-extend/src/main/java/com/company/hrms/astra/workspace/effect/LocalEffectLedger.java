package com.company.hrms.astra.workspace.effect;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.workspace.sandbox.UserSandbox;
import com.company.hrms.astra.workspace.sandbox.UserSandbox.Home;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.*;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;
import static java.nio.file.StandardOpenOption.*;

/** 同卷预提交回执。所有可变状态都在单次调用内，跨会话的配额与提交共享用户写锁。 */
public final class LocalEffectLedger {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Set<String> FORMATS = Set.of("txt", "md", "csv", "json", "docx", "pdf", "xlsx");
    private static final String DELETE = "file_delete";
    private static final String MOVE = "file_move";
    private static final String COPY = "file_copy";

    /** 延迟生成文件内容，命中回执时不再读取编辑源或重新生成文档。 */
    @FunctionalInterface
    public interface Generator {
        void write(Path target, OutputStream output) throws IOException;
    }

    public ObjectNode execute(Home home, String name, ToolInvocation invocation, Generator generator) throws IOException {
        String id = invocation.effectId();
        UserSandbox.requireIdentifier(id);
        return home.locked(() -> {
            var marker = home.marker(id);
            var args = invocation.arguments();
            String targetPath = args.path("targetPath").asText(args.path("path").asText());
            Path target = home.resolve(targetPath);
            if (Files.exists(marker, NOFOLLOW_LINKS)) {
                ObjectNode record = JSON.readValue(Files.readAllBytes(marker), ObjectNode.class);
                require(id.equals(record.path("effectId").asText()) && name.equals(record.path("toolName").asText())
                        && targetPath.equals(record.path("targetPath").asText()), "副作用标识与请求不一致");
                return finish(home, marker, record);
            }
            var record = JSON.createObjectNode().put("effectId", id).put("toolName", name).put("targetPath", targetPath);
            if (DELETE.equals(name) || MOVE.equals(name)) {
                prepareMove(home, record, args, target);
            } else {
                prepareFile(home, record, args, target, generator);
            }
            persist(marker, record);
            return finish(home, marker, record);
        });
    }

    private static void prepareMove(Home home, ObjectNode record, JsonNode args, Path target) throws IOException {
        boolean delete = DELETE.equals(record.path("toolName").asText());
        Path source = delete ? target : home.resolve(args.path("sourcePath").asText());
        boolean directory = Files.isDirectory(source, NOFOLLOW_LINKS);
        require(directory || Files.isRegularFile(source, NOFOLLOW_LINKS), "源路径不存在");
        if (delete) {
            record.put("slot", System.currentTimeMillis() + "_" + record.path("effectId").asText());
        } else {
            require(!target.startsWith(source), "不能移动到自身或子目录");
            checkTarget(target, args.path("overwrite").asBoolean(), directory);
            record.put("sourcePath", home.relative(source));
        }
        if (directory) {
            try (var tree = Files.walk(source)) {
                tree.forEach(UserSandbox::checkLink);
            }
        }
        describe(record, source);
    }

    private static void prepareFile(Home home, ObjectNode record, JsonNode args, Path target,
                                    Generator generator) throws IOException {
        String name = record.path("toolName").asText();
        checkTarget(target, args.path("overwrite").asBoolean(!COPY.equals(name)), false);
        require(!"file_edit".equals(name) || Files.isRegularFile(target, NOFOLLOW_LINKS), "编辑源无效");
        Files.createDirectories(target.getParent());
        var temporary = temporary(target, record);
        long replaced = Files.exists(target, NOFOLLOW_LINKS) ? Files.size(target) : 0;
        long available = home.limits().userQuotaBytes() - home.usedBytes() + replaced;
        long maximum = Math.min(available, home.limits().maxWriteBytes());
        // 未落回执的临时文件可能只写了一半，必须从头生成。
        Files.deleteIfExists(temporary);
        var out = new LimitedOutput(Files.newOutputStream(temporary, CREATE_NEW, WRITE, NOFOLLOW_LINKS), maximum);
        try (out) {
            if (COPY.equals(name)) {
                Path source = home.resolve(args.path("sourcePath").asText());
                require(!source.equals(target) && Files.isRegularFile(source, NOFOLLOW_LINKS), "复制源无效");
                Files.copy(source, out);
            } else {
                generator.write(target, out);
            }
            out.checkQuota(null);
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(temporary);
            // POI 可能包装底层写异常，以本次输出流实际触发的限额为准，保持 413 语义。
            out.checkQuota(failure);
            throw failure;
        }
        try {
            if ("json".equals(extension(target)) && "file_edit".equals(name)) {
                // 实际输出已经受字节配额限制，在提交前验证完整 JSON，避免拼接无效内容。
                try (var in = Files.newInputStream(temporary, NOFOLLOW_LINKS)) {
                    var tree = JSON.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                            .readTree(in);
                    require(tree != null && !tree.isMissingNode(), "替换后 JSON 无效");
                }
            }
            describe(record, temporary);
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(temporary);
            throw failure;
        }
    }

    private static void checkTarget(Path target, boolean overwrite, boolean directory) {
        if (!directory) {
            extension(target);
        }
        if (Files.exists(target, NOFOLLOW_LINKS)) {
            require(overwrite && Files.isDirectory(target, NOFOLLOW_LINKS) == directory, "目标已存在或类型不匹配");
        }
    }

    public static String extension(Path path) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String suffix = name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        require(dot > 0 && FORMATS.contains(suffix), "文件扩展名不受支持");
        return suffix;
    }

    private static void describe(ObjectNode record, Path source) throws IOException {
        boolean directory = Files.isDirectory(source, NOFOLLOW_LINKS);
        long size = directory ? 0 : Files.size(source);
        String digest = directory ? null : digest(source);
        record.put("sizeBytes", size).put("sha256", digest).put("directory", directory);
        record.putObject("summaryJson").put("path", record.get("targetPath").asText())
                .put("sizeBytes", size).put("sha256", digest);
    }

    public static String digest(Path file) throws IOException {
        UserSandbox.checkLink(file);
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            input.transferTo(new java.security.DigestOutputStream(OutputStream.nullOutputStream(), digest));
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException cause) {
            throw new IllegalStateException("缺少 SHA-256", cause);
        }
    }

    private static ObjectNode finish(Home home, Path marker, ObjectNode record) throws IOException {
        var summary = (ObjectNode) record.get("summaryJson");
        if (record.hasNonNull("completedAt")) {
            return summary;
        }
        String path = record.get("targetPath").asText();
        Path target = home.resolve(path);
        Path source;
        if (record.has("slot")) {
            source = target;
            target = home.trash(record.get("slot").asText(), path);
        } else if (record.has("sourcePath")) {
            source = home.resolve(record.get("sourcePath").asText());
        } else {
            source = temporary(target, record);
        }
        // 两次改名之间宕机时，源已消失就只验目标，不能再做一次替换。
        // 回收站槽位按副作用唯一。已移入后即使原路径重建，也不能删除新内容。
        boolean trashed = record.has("slot") && Files.exists(target, NOFOLLOW_LINKS);
        if (!trashed && Files.exists(source, NOFOLLOW_LINKS)) {
            verify(record, source);
            if (!record.has("slot") && !record.has("sourcePath")) {
                try {
                    home.checkBytes(Files.size(source), Files.exists(target, NOFOLLOW_LINKS) ? Files.size(target) : 0);
                } catch (AstraException failure) {
                    // 重启期间其他会话可能用完配额，尚未提交的生成物不能滞留在用户目录。
                    Files.deleteIfExists(source);
                    Files.deleteIfExists(marker);
                    throw failure;
                }
            }
            Files.createDirectories(target.getParent());
            try {
                Files.move(source, target, ATOMIC_MOVE, REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                if (target.getParent().equals(source.getParent())) {
                    throw unsupported;
                }
                Files.move(source, target, REPLACE_EXISTING);
            }
        }
        verify(record, target);
        persist(marker, record.put("completedAt", Instant.now().toString()));
        return summary;
    }

    private static void verify(ObjectNode record, Path path) throws IOException {
        if (record.path("directory").asBoolean()) {
            require(Files.isDirectory(path, NOFOLLOW_LINKS), "目录回执不匹配");
            return;
        }
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) == record.get("sizeBytes").asLong()
                && Sha256.constantTimeEquals(record.get("sha256").asText(), digest(path)), "文件回执不匹配");
    }

    private static Path temporary(Path target, ObjectNode record) {
        var temp = target.resolveSibling("." + target.getFileName() + "." + record.get("effectId").asText() + ".tmp");
        UserSandbox.checkLink(temp);
        return temp;
    }

    private static void persist(Path path, ObjectNode record) throws IOException {
        Path tmp = path.resolveSibling("." + path.getFileName() + ".tmp");
        UserSandbox.checkLink(tmp);
        Files.deleteIfExists(tmp);
        Files.write(tmp, JSON.writeValueAsBytes(record), CREATE_NEW, NOFOLLOW_LINKS);
        Files.move(tmp, path, ATOMIC_MOVE, REPLACE_EXISTING);
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new AstraException(ErrorCode.E_RELATION, message);
        }
    }

    private static final class LimitedOutput extends java.io.FilterOutputStream {
        private long remaining;

        LimitedOutput(OutputStream out, long remaining) {
            super(out);
            this.remaining = remaining;
        }

        @Override
        public void write(byte[] data, int offset, int length) throws IOException {
            reserve(length);
            out.write(data, offset, length);
        }

        @Override
        public void write(int value) throws IOException {
            reserve(1);
            out.write(value);
        }

        private void reserve(int length) {
            remaining -= length;
            checkQuota(null);
        }

        private void checkQuota(Throwable cause) {
            if (remaining < 0) {
                throw new AstraException(ErrorCode.E_QUOTA, "文件大小或配额超限", Map.of(), cause);
            }
        }
    }
}
