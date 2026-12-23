package com.company.hrms.astra.workspace;

import com.company.hrms.astra.protocol.*;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.workspace.config.WorkspaceProperties;
import com.company.hrms.astra.workspace.effect.LocalEffectLedger;
import com.company.hrms.astra.workspace.sandbox.UserSandbox;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

class UserSandboxTest {
    @TempDir Path root;
    private static final Actor OWNER = new Actor("RL01", "员工", null, null, List.of());
    private final LocalEffectLedger effects = new LocalEffectLedger();
    private final JsonMapper json = new JsonMapper();

    @Test
    void expiresOnlyFilesStrictlyOlderThanDefaultRetentionAndPreservesReservedDirectories() throws Exception {
        var sandbox = new UserSandbox(new WorkspaceProperties(root, 20, 10, 15, 7));
        var home = sandbox.home(OWNER);
        var now = java.time.Instant.parse("2026-12-22T04:00:00Z");
        var cutoff = now.minus(java.time.Duration.ofDays(90));
        var path = Files.createFile(home.resolve("uploads/a.txt"));
        Files.setLastModifiedTime(path, java.nio.file.attribute.FileTime.from(cutoff));
        assertThat(sandbox.purgeExpired(now, 90)).isZero();
        assertThat(path).exists();
        assertThat(sandbox.purgeExpired(now.plusSeconds(1), 90)).isZero();
        assertThat(path).doesNotExist();
        assertThat(home.resolve("uploads")).isDirectory();
        assertThat(home.resolve("outputs")).isDirectory();
    }

    @Test
    void rejectsEscapeInternalNamesAndLinksEvenInParents() throws Exception {
        var sandbox = new UserSandbox(new WorkspaceProperties(root, 20, 10, 15, 7));
        var home = sandbox.home(OWNER);
        Files.createSymbolicLink(root.resolve("RL01/outputs/link"), root);
        for (String path : List.of("", "..", "/etc", "C:/a", "\\bad", "outputs/../a", ".trash/a",
                ".astra", "outputs/.tmp", "a\0b", "outputs/link/a", "outputs/link")) {
            assertThatThrownBy(() -> home.resolve(path)).isInstanceOfSatisfying(AstraException.class,
                    e -> assertThat(e.code()).isEqualTo(ErrorCode.E_FORBIDDEN));
        }
        Files.createSymbolicLink(root.resolve("RL02"), root.resolve("RL01"));
        for (String owner : List.of("RL02", "../RL01", "a".repeat(65))) {
            assertThatThrownBy(() -> sandbox.home(new Actor(owner, "员工", null, null, List.of())))
                    .isInstanceOf(AstraException.class);
        }
        assertThat(home.visible("", 5)).hasSize(2);
    }

    @Test
    void checksActualDeltaCleansTemporaryFilesAndResumesBothRenameWindows() throws Exception {
        var home = new UserSandbox(new WorkspaceProperties(root, 20, 10, 15, 7)).home(OWNER);
        write(home, "a", "1", 10);
        write(home, "a", "2", 9);
        assertThatThrownBy(() -> write(home, "b", "3", 7)).isInstanceOfSatisfying(AstraException.class,
                e -> assertThat(e.code()).isEqualTo(ErrorCode.E_QUOTA));
        assertThatThrownBy(() -> write(home, "a", "4", 11)).isInstanceOf(AstraException.class);
        assertThat(home.resolve("outputs")).isDirectoryContaining(p -> p.endsWith("a.txt"))
                .isDirectoryNotContaining(p -> p.getFileName().toString().startsWith("."));
        var target = home.resolve("outputs/a.txt");
        var marker = home.marker("2");
        var record = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(marker.toFile());
        record.remove("completedAt");
        json.writeValue(marker.toFile(), record);
        Files.move(target, target.resolveSibling(".a.txt.2.tmp"));
        write(home, "a", "2", 100);
        assertThat(target).hasSize(9);
        json.writeValue(marker.toFile(), record);
        write(home, "a", "2", 100);
        assertThat(home.usedBytes()).isEqualTo(9);
        effects.execute(home, "file_delete", invocation("a", "5"), null);
        effects.execute(home, "file_delete", invocation("a", "5"), null);
        assertThat(home.usedBytes()).isZero();
        assertThat(target).doesNotExist();
    }

    @Test
    void doesNotDeleteRecreatedSourceOrCommitPendingFileOverQuota() throws Exception {
        var home = new UserSandbox(new WorkspaceProperties(root, 20, 10, 15, 7)).home(OWNER);
        write(home, "a", "1", 10);
        effects.execute(home, "file_delete", invocation("a", "2"), null);
        reopen(home.marker("2"));
        write(home, "a", "3", 9);
        effects.execute(home, "file_delete", invocation("a", "2"), null);
        var target = home.resolve("outputs/a.txt");
        assertThat(target).hasSize(9);

        reopen(home.marker("3"));
        var temporary = target.resolveSibling(".a.txt.3.tmp");
        Files.move(target, temporary);
        write(home, "b", "4", 8);
        assertThatThrownBy(() -> write(home, "a", "3", 9)).isInstanceOfSatisfying(AstraException.class,
                e -> assertThat(e.code()).isEqualTo(ErrorCode.E_QUOTA));
        assertThat(temporary).doesNotExist();
        assertThat(target).doesNotExist();
        assertThat(home.usedBytes()).isEqualTo(8);
    }

    private void reopen(Path marker) throws IOException {
        var record = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(marker.toFile());
        record.remove("completedAt");
        json.writeValue(marker.toFile(), record);
    }

    private ToolInvocation invocation(String name, String id) {
        var args = json.createObjectNode().put("path", "outputs/" + name + ".txt");
        return new ToolInvocation("session", OWNER, "call", args, id);
    }

    private void write(UserSandbox.Home home, String name, String id, int count) throws IOException {
        effects.execute(home, "file_write", invocation(name, id), (target, out) -> out.write(new byte[count]));
    }
}
