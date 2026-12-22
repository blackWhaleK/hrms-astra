package com.company.hrms.astra.workspace.format;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import org.apache.poi.openxml4j.util.ZipSecureFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/** 在解析 OOXML 前流式验证所有条目，包括 Office 读取器可能跳过的未引用内容。 */
final class OfficeArchive {
    private static final long ENTRY_BYTES = 32L << 20;
    private static final long ARCHIVE_BYTES = 64L << 20;
    private static final double MIN_RATIO = 0.01;
    static {
        ZipSecureFile.setMinInflateRatio(MIN_RATIO);
        ZipSecureFile.setMaxEntrySize(ENTRY_BYTES);
    }

    private OfficeArchive() {}

    static void check(Path file) {
        try (var zip = new ZipSecureFile(file.toFile())) {
            var entries = zip.getEntries();
            long remaining = ARCHIVE_BYTES;
            long count = 0;
            byte[] buffer = new byte[8192];
            while (entries.hasMoreElements()) {
                DocumentPage.require(++count <= ZipSecureFile.getMaxFileCount());
                var entry = entries.nextElement();
                try (var in = zip.getInputStream(entry)) {
                    int length;
                    while ((length = in.read(buffer)) >= 0) {
                        remaining -= length;
                        DocumentPage.require(remaining >= 0);
                    }
                }
            }
        } catch (IOException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "Office 压缩包损坏或超出安全限制", Map.of(), cause);
        }
    }
}
