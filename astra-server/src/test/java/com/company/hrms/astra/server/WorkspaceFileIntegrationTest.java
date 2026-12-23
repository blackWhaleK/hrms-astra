package com.company.hrms.astra.server;

import com.company.hrms.astra.server.ServerIntegrationTest.Api;
import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.workspace.format.XlsxDocumentCodec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;

import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.company.hrms.astra.server.McpIntegrationTest.*;
import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class WorkspaceFileIntegrationTest {
    static final String FILES = "/api/v1/files";
    static final String BODY = "M9_FILE_BODY_ae921\n第二行\n第三行";
    @TempDir Path root;

    @Test
    void onlyOwnerCanBrowsePreviewDownloadAndTrashValidatedUploads() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway()) {
            var args = new ArrayList<>(List.of(resources.arguments(gateway.url())));
            args.add("--astra.workspace.root=" + root);
            try (var app = SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new))) {
                var client = api(app);
                verifyFiles(client);
                verifyRejects(client);
                verifyDocuments(client);
            }
        }
    }

    private void verifyFiles(Api client) throws Exception {
        client.get(FILES, null, 401);
        var first = upload(client, "a b.md", BODY.getBytes(UTF_8), 201);
        assertThat(first.path("path").asText()).isEqualTo("uploads/a b.md");
        assertThat(first.path("sha256").asText()).hasSize(64);
        assertThat(first.path("updatedAt").asText()).isNotEmpty();
        assertThat(first.path("mimeType").asText()).isEqualTo("text/markdown");
        for (int i = 1; i <= 2; i++) {
            assertThat(upload(client, "a b.md", new byte[]{65}, 201).path("fileName").asText())
                    .isEqualTo("a b(" + i + ").md");
        }
        var home = root.resolve(EMPLOYEE);
        Files.writeString(home.resolve("uploads/.orphan.tmp"), "hidden");
        var listing = client.get(FILES + "?dir=uploads&rlzy_id=" + ADMIN, EMPLOYEE, 200);
        assertThat(listing.path("usedBytes").asLong()).isEqualTo(BODY.getBytes(UTF_8).length + 2);
        assertThat(listing.path("quotaBytes").asLong()).isEqualTo(1L << 30);
        assertThat(listing.path("items")).hasSize(3);
        var path = "?path=uploads/a%20b.md";
        var preview = client.get(FILES + "/preview" + path + "&offset=2&limit=1", EMPLOYEE, 200);
        assertThat(preview.at("/content/0/text").asText()).isEqualTo("第二行");
        assertThat(preview.get("nextOffset").asInt()).isEqualTo(3);
        client.get(FILES + "/preview" + path, ADMIN, 400);
        var download = HttpClient.newHttpClient().send(client.request(FILES + "/content" + path, EMPLOYEE).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(download.headers().firstValue("Content-Disposition")).contains("attachment; filename*=UTF-8''a%20b.md");
        assertThat(download.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(download.body()).isEqualTo(BODY);
        client.delete(FILES + path, EMPLOYEE, 204);
        assertThat(client.get(FILES, EMPLOYEE, 200).path("usedBytes").asLong()).isEqualTo(2);
        client.delete(FILES + "?path=uploads", EMPLOYEE, 204);
        var empty = client.get(FILES, EMPLOYEE, 200);
        assertThat(empty.path("usedBytes").asLong()).isZero();
        assertThat(empty.path("items")).hasSize(2);
        try (var trash = Files.list(home.resolve(".trash"))) {
            assertThat(trash.count()).isEqualTo(2);
        }
    }

    private void verifyRejects(Api client) throws Exception {
        Path home = root.resolve(EMPLOYEE);
        Files.createSymbolicLink(home.resolve("link"), root.resolve(ADMIN));
        for (var path : List.of("../" + ADMIN, ".trash", ".astra", "link", "/etc", "uploads/.x.tmp")) {
            assertThat(client.get(FILES + "?dir=" + path, EMPLOYEE, 403).path("code").asText()).isEqualTo("E_FORBIDDEN");
            client.get(FILES + "/content?path=" + path, EMPLOYEE, 403);
            client.delete(FILES + "?path=" + path, EMPLOYEE, 403);
        }
        upload(client, "../a.txt", new byte[1], 403);
        for (String name : List.of("bad.exe", "bad.pdf", "bad.xlsx", "bad.docx", "bad.json")) {
            assertThat(upload(client, name, BODY.getBytes(UTF_8), 400).toString()).contains("E_RELATION").doesNotContain("M9_FILE_BODY");
        }
        upload(client, "bad.csv", new byte[]{0}, 400);
        upload(client, "bad.txt", new byte[]{(byte) 0xff}, 400);
        upload(client, "bad.md", "%PDF-fake".getBytes(UTF_8), 400);
        var zip = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(zip)) {
            out.putNextEntry(new ZipEntry("xl/workbook.xml"));
            out.write(new byte[1 << 20]);
        }
        upload(client, "bomb.xlsx", zip.toByteArray(), 400);
        assertThat(upload(client, "large.txt", new byte[(20 << 20) + 1], 413).path("code").asText()).isEqualTo("E_QUOTA");
        assertThat(upload(client, "request.txt", new byte[26 << 20], 413).path("code").asText()).isEqualTo("E_QUOTA");
        Path full = home.resolve("outputs/full.txt");
        try (var file = new RandomAccessFile(full.toFile(), "rw")) {
            file.setLength(1L << 30);
            assertThat(upload(client, "extra.txt", new byte[]{65}, 413).path("code").asText()).isEqualTo("E_QUOTA");
        }
        Files.delete(full);
        try (var uploads = Files.list(home.resolve("uploads"))) {
            assertThat(uploads).isEmpty();
        }
    }

    private void verifyDocuments(Api client) throws Exception {
        var uploaded = upload(client, "摘要.json", "{\"valid\":true}".getBytes(UTF_8), 201);
        assertThat(uploaded.path("fileName").asText()).isEqualTo("摘要.json");
        var out = new ByteArrayOutputStream();
        new XlsxDocumentCodec().write(new JsonMapper().readTree("""
                [{"name":"One","rows":[[1]]},{"name":"Two","rows":[[2],[3]]}]
                """), out);
        upload(client, "a.docx", out.toByteArray(), 400);
        upload(client, "a.xlsx", out.toByteArray(), 201);
        String preview = FILES + "/preview?offset=2&limit=1&path=uploads/a.";
        upload(client, "a.csv", "name,note\nA,\"one,\ntwo\"\nB,three".getBytes(UTF_8), 201);
        var csv = client.get(preview + "csv&sheet=CSV", EMPLOYEE, 200);
        assertThat(csv.at("/content/0/1").asText()).isEqualTo("one,\ntwo");
        assertThat(csv.path("nextOffset").asInt()).isEqualTo(3);
        assertThat(client.get(preview + "csv", EMPLOYEE, 200).at("/content/0/line").asInt()).isEqualTo(2);
        var sheet = client.get(preview + "xlsx&sheet=Two", EMPLOYEE, 200);
        assertThat(sheet.get("sheets")).hasSize(2);
        assertThat(sheet.at("/content/0/0").asInt()).isEqualTo(3);
        out.reset();
        try (var doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("first");
            doc.createParagraph().createRun().setText("second");
            doc.write(out);
        }
        upload(client, "a.xlsx", out.toByteArray(), 400);
        upload(client, "a.docx", out.toByteArray(), 201);
        assertThat(client.get(preview + "docx", EMPLOYEE, 200).at("/content/0").asText()).isEqualTo("second");
        out.reset();
        try (var pdf = new PDDocument()) {
            pdf.addPage(new PDPage());
            pdf.addPage(new PDPage());
            pdf.save(out);
        }
        upload(client, "a.pdf", out.toByteArray(), 201);
        assertThat(client.get(preview + "pdf", EMPLOYEE, 200).at("/content/0/page").asInt()).isEqualTo(2);
    }

    static JsonNode upload(Api client, String name, byte[] data, int status) throws Exception {
        var body = BodyPublishers.concat(BodyPublishers.ofString("--astra\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + name + "\"\r\nContent-Type: application/octet-stream\r\n\r\n"), BodyPublishers.ofByteArray(data),
                BodyPublishers.ofString("\r\n--astra--\r\n"));
        return client.json(client.request(FILES, EMPLOYEE).header("Content-Type", "multipart/form-data; boundary=astra")
                .POST(body), status);
    }
}
