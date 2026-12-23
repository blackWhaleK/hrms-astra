package com.company.hrms.astra.workspace.sandbox;

import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.file.FileVisitResult.CONTINUE;
import static java.nio.file.FileVisitResult.SKIP_SUBTREE;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** 在单个用户写锁内巡检，不跟随符号链接，按文件类别区分修改时间和回收时间。 */
final class WorkspaceRetention extends SimpleFileVisitor<Path> {
    private static final int TEMP_HOURS = 24;
    private static final int MARKER_DAYS = 90;
    private static final Pattern SLOT = Pattern.compile("([0-9]{1,18})_[A-Za-z0-9_-]+");
    private static final Pattern STAGED = Pattern.compile("\\.(.+)\\.([A-Za-z0-9_-]{1,64})\\.tmp");
    private static final JsonMapper JSON = new JsonMapper();

    private final Path internal;
    private final Path effects;
    private final Path trash;
    private final Set<Path> reserved;
    private final Instant fileCutoff;
    private final Instant trashCutoff;
    private final Instant tempCutoff;
    private final Instant markerCutoff;

    WorkspaceRetention(Path root, Instant now, int retentionDays, int trashDays) {
        internal = root.resolve(".astra");
        effects = internal.resolve("effects");
        trash = root.resolve(".trash");
        reserved = Set.of(root, root.resolve("uploads"), root.resolve("outputs"), internal, effects, trash);
        fileCutoff = now.minus(retentionDays, ChronoUnit.DAYS);
        trashCutoff = now.minus(trashDays, ChronoUnit.DAYS);
        tempCutoff = now.minus(TEMP_HOURS, ChronoUnit.HOURS);
        markerCutoff = now.minus(MARKER_DAYS, ChronoUnit.DAYS);
    }

    @Override
    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
        if (trash.equals(dir.getParent())) {
            // rename 不更新被移入文件的 mtime。槽位前缀才是软删除时间，不能提前删除刚回收的老文件。
            var match = SLOT.matcher(dir.getFileName().toString());
            Instant moved = match.matches() ? Instant.ofEpochMilli(Long.parseLong(match.group(1)))
                    : attrs.lastModifiedTime().toInstant();
            return moved.isBefore(trashCutoff) ? CONTINUE : SKIP_SUBTREE;
        }
        if (dir.startsWith(internal) && !reserved.contains(dir)) {
            return SKIP_SUBTREE;
        }
        return CONTINUE;
    }

    @Override
    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
        if (attrs.isRegularFile() && expired(file, attrs.lastModifiedTime().toInstant())) {
            Files.deleteIfExists(file);
        }
        return CONTINUE;
    }

    private boolean expired(Path file, Instant modified) throws IOException {
        if (file.startsWith(trash)) {
            return !trash.equals(file.getParent()) || modified.isBefore(trashCutoff);
        }
        String name = file.getFileName().toString();
        if (name.startsWith(".") && name.endsWith(".tmp")) {
            return modified.isBefore(tempCutoff) && !pendingRename(file);
        }
        if (file.startsWith(internal)) {
            return effects.equals(file.getParent()) && name.endsWith(".json") && modified.isBefore(markerCutoff);
        }
        return modified.isBefore(fileCutoff);
    }

    private boolean pendingRename(Path file) throws IOException {
        // 已预提交但尚未改名的文件仍是 LOCAL 冷恢复的输入，不能按孤立文件清理。
        var match = STAGED.matcher(file.getFileName().toString());
        if (!match.matches() || file.startsWith(internal)) {
            return false;
        }
        Path marker = effects.resolve(match.group(2) + ".json");
        if (!Files.isRegularFile(marker, NOFOLLOW_LINKS)
                || Files.getLastModifiedTime(marker, NOFOLLOW_LINKS).toInstant().isBefore(markerCutoff)) {
            return false;
        }
        try (var in = Files.newInputStream(marker, NOFOLLOW_LINKS)) {
            var record = JSON.readTree(in);
            String target = internal.getParent().relativize(file.resolveSibling(match.group(1))).toString();
            return !record.hasNonNull("completedAt") && target.equals(record.path("targetPath").asText());
        }
    }

    @Override
    public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
        if (failure != null) {
            throw failure;
        }
        if (reserved.contains(dir)) {
            return CONTINUE;
        }
        try (var children = Files.newDirectoryStream(dir)) {
            if (children.iterator().hasNext()) {
                return CONTINUE;
            }
        }
        Files.deleteIfExists(dir);
        return CONTINUE;
    }
}
