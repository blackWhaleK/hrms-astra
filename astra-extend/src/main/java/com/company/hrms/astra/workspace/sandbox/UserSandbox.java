package com.company.hrms.astra.workspace.sandbox;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.workspace.config.WorkspaceProperties;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** 线程安全的用户目录入口。只信任 Actor，所有可见路径均逐段拒绝链接和隐藏目录。 */
public final class UserSandbox {
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final int MAX_DEPTH = 64;
    private static final int LOCK_STRIPES = 128;
    private static final Object[] LOCKS = IntStream.range(0, LOCK_STRIPES).mapToObj(i -> new Object()).toArray();
    private final WorkspaceProperties limits;

    public UserSandbox(WorkspaceProperties limits) {
        this.limits = limits;
    }

    public Home home(Actor actor) throws IOException {
        return home(actor.rlzyId());
    }

    /** 仅遍历共享卷现有用户目录，单个沙箱损坏不应阻止其他用户的清理。 */
    public int purgeExpired(Instant now, int retentionDays) throws IOException {
        if (retentionDays <= 0) {
            throw new IllegalArgumentException("保留天数须为正数");
        }
        checkLink(limits.root());
        if (Files.notExists(limits.root(), NOFOLLOW_LINKS)) {
            return 0;
        }
        int failures = 0;
        try (var owners = Files.newDirectoryStream(limits.root())) {
            for (Path path : owners) {
                String owner = path.getFileName().toString();
                if (!IDENTIFIER.matcher(owner).matches() || !Files.isDirectory(path, NOFOLLOW_LINKS)) {
                    continue;
                }
                // 共享卷或挂载点可能存在其他目录，不能仅凭目录名像人员标识就删除其中的文件。
                if (Files.notExists(path.resolve(".astra"), NOFOLLOW_LINKS)
                        && Files.notExists(path.resolve("uploads"), NOFOLLOW_LINKS)
                        && Files.notExists(path.resolve("outputs"), NOFOLLOW_LINKS)
                        && Files.notExists(path.resolve(".trash"), NOFOLLOW_LINKS)) {
                    continue;
                }
                try {
                    var home = home(owner);
                    home.locked(() -> Files.walkFileTree(home.root,
                            new WorkspaceRetention(home.root, now, retentionDays, limits.trashRetentionDays())));
                } catch (IOException | RuntimeException failure) {
                    // 文件名和解析异常可能含正文，仅向定时任务报告失败计数。
                    failures++;
                }
            }
        }
        return failures;
    }

    private Home home(String owner) throws IOException {
        requireIdentifier(owner);
        checkLink(limits.root());
        Files.createDirectories(limits.root());
        Path base = limits.root().toRealPath();
        Path root = directory(base.resolve(owner));
        // 不允许大小写不敏感卷上的两个身份映射到同一目录。
        if (!root.toRealPath().getFileName().toString().equals(owner)) {
            throw forbidden();
        }
        for (String name : List.of("uploads", "outputs", ".astra", ".trash")) {
            directory(root.resolve(name));
        }
        directory(root.resolve(".astra/effects"));
        return new Home(root);
    }

    public static void requireIdentifier(String value) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw forbidden();
        }
    }

    private static Path directory(Path path) throws IOException {
        checkLink(path);
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) {
            Files.createDirectories(path);
        }
        checkLink(path);
        return path;
    }

    public static void checkLink(Path path) {
        if (Files.isSymbolicLink(path)) {
            throw forbidden();
        }
    }

    private static AstraException forbidden() {
        return new AstraException(ErrorCode.E_FORBIDDEN, "工作区路径不可访问");
    }

    /** 在当前用户的写锁内执行配额检查和提交。 */
    @FunctionalInterface
    public interface Mutation<T> {
        T run() throws IOException;
    }

    /** 绑定单个可信身份，既不缓存文件属性，也不缓存配额。 */
    public final class Home {
        private final Path root;

        private Home(Path root) {
            this.root = root;
        }

        public <T> T locked(Mutation<T> mutation) throws IOException {
            // JVM 条带锁避免同进程重叠 FileLock，多副本由共享卷上的同一文件锁串行写入。
            synchronized (LOCKS[Math.floorMod(root.hashCode(), LOCK_STRIPES)]) {
                Path lock = checked(".astra/write.lock");
                try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
                     var lease = channel.lock()) {
                    return mutation.run();
                }
            }
        }

        public WorkspaceProperties limits() {
            return limits;
        }

        public Path resolve(String relative) throws IOException {
            if (relative == null || relative.isBlank() || relative.startsWith("/") || relative.contains("\\")
                    || relative.chars().anyMatch(Character::isISOControl) || relative.contains(":")) {
                throw forbidden();
            }
            String[] segments = relative.split("/", -1);
            if (segments.length > MAX_DEPTH) {
                throw forbidden();
            }
            for (String segment : segments) {
                if (segment.isBlank() || segment.startsWith(".")) {
                    throw forbidden();
                }
            }
            return checked(relative);
        }

        public Path listing(String relative) throws IOException {
            return "".equals(relative) || ".".equals(relative) ? root : resolve(relative);
        }

        public Path marker(String id) throws IOException {
            requireIdentifier(id);
            return checked(".astra/effects/" + id + ".json");
        }

        public Path trash(String slot, String relative) throws IOException {
            if (!slot.matches("[0-9]+_[A-Za-z0-9_-]{1,64}")) {
                throw forbidden();
            }
            resolve(relative);
            return checked(".trash/" + slot + "/" + relative);
        }

        private Path checked(String relative) throws IOException {
            Path path = root.resolve(relative).normalize();
            if (!path.startsWith(root)) {
                throw forbidden();
            }
            checkLink(root);
            Path current = root;
            for (Path segment : root.relativize(path)) {
                current = current.resolve(segment);
                checkLink(current);
                if (Files.exists(current, NOFOLLOW_LINKS) && !current.toRealPath(NOFOLLOW_LINKS).startsWith(root)) {
                    throw forbidden();
                }
            }
            return path;
        }

        public String relative(Path path) {
            return root.relativize(path).toString();
        }

        public List<Path> visible(String relative, int depth) throws IOException {
            Path dir = listing(relative);
            if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) {
                throw new AstraException(ErrorCode.E_RELATION, "目录不存在");
            }
            var items = new ArrayList<Path>();
            Files.walkFileTree(dir, java.util.Set.of(), depth, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attrs) {
                    if (dir.equals(path)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (hidden(path)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    items.add(path);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) {
                    if (!hidden(path) && (attrs.isRegularFile() || attrs.isDirectory())) {
                        items.add(path);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            items.sort(Comparator.comparing(this::relative));
            return items;
        }

        private boolean hidden(Path path) {
            return path.getFileName().toString().startsWith(".");
        }

        public long usedBytes() throws IOException {
            long used = 0;
            for (Path path : visible("", Integer.MAX_VALUE)) {
                if (Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                    used = Math.addExact(used, Files.size(path));
                }
            }
            return used;
        }

        public void checkUpload(long bytes) throws IOException {
            if (bytes < 0 || bytes > limits.maxUploadBytes() || bytes > limits.userQuotaBytes() - usedBytes()) {
                throw new AstraException(ErrorCode.E_QUOTA, "文件大小或工作区配额超限");
            }
        }

        public void softDelete(String relative) throws IOException {
            locked(() -> {
                Path source = resolve(relative);
                if (!Files.isRegularFile(source, NOFOLLOW_LINKS) && !Files.isDirectory(source, NOFOLLOW_LINKS)) {
                    throw new AstraException(ErrorCode.E_RELATION, "文件或目录不存在");
                }
                String slot = System.currentTimeMillis() + "_" + java.util.UUID.randomUUID();
                Path destination = trash(slot, relative);
                Files.createDirectories(destination.getParent());
                Files.move(source, destination);
                return null;
            });
        }

        public void checkBytes(long size, long replacedBytes) throws IOException {
            if (size > limits.maxWriteBytes() || size > limits.userQuotaBytes() - usedBytes() + replacedBytes) {
                throw new AstraException(ErrorCode.E_QUOTA, "文件大小或工作区配额超限");
            }
        }
    }
}
