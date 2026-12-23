package com.company.hrms.astra.server.workspace;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.workspace.effect.LocalEffectLedger;
import com.company.hrms.astra.workspace.format.WorkspaceDocuments;
import com.company.hrms.astra.workspace.sandbox.UserSandbox.Home;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** 上传只在文件校验通过后发布，编号和配额与工具写操作共享同一用户锁。 */
final class WorkspaceUpload {
    private WorkspaceUpload() {}

    record Receipt(String path, String fileName, long sizeBytes, String mimeType, String sha256, Instant updatedAt) {}

    static Receipt save(Home home, MultipartFile file) throws IOException {
        String name = file.getOriginalFilename();
        if (name == null || name.contains("/")) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "上传名称不可包含路径");
        }
        return home.locked(() -> {
            Path target = available(home, name);
            String type = LocalEffectLedger.extension(target);
            home.checkUpload(file.getSize());
            Path temp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
            try {
                copy(file, temp);
                WorkspaceDocuments.validateUpload(temp, type);
                String digest = LocalEffectLedger.digest(temp);
                // 同目录移动且不使用 REPLACE_EXISTING，避免覆盖已经存在的用户文件。
                Files.move(temp, target);
                return new Receipt(home.relative(target), target.getFileName().toString(), file.getSize(),
                        WorkspaceDocuments.mimeType(target), digest, Files.getLastModifiedTime(target, NOFOLLOW_LINKS).toInstant());
            } finally {
                Files.deleteIfExists(temp);
            }
        });
    }

    private static Path available(Home home, String name) throws IOException {
        Path target = home.resolve("uploads/" + name);
        LocalEffectLedger.extension(target);
        int dot = name.lastIndexOf('.');
        for (int index = 1; Files.exists(target, NOFOLLOW_LINKS); index++) {
            target = home.resolve("uploads/" + name.substring(0, dot) + "(" + index + ")" + name.substring(dot));
        }
        return target;
    }

    private static void copy(MultipartFile file, Path temp) throws IOException {
        long remaining = file.getSize();
        try (var in = file.getInputStream(); var out = Files.newOutputStream(temp, NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[8192];
            int length;
            while ((length = in.read(buffer)) != -1) {
                remaining -= length;
                if (remaining < 0) {
                    throw new AstraException(ErrorCode.E_QUOTA, "上传超出核准大小");
                }
                out.write(buffer, 0, length);
            }
            if (remaining != 0) {
                throw new AstraException(ErrorCode.E_RELATION, "上传不完整");
            }
        }
    }
}
