package com.company.hrms.astra.server.workspace;

import com.company.hrms.astra.server.identity.RlzyIdentityFilter;
import com.company.hrms.astra.workspace.format.WorkspaceDocuments;
import com.company.hrms.astra.workspace.sandbox.UserSandbox;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;

/** 无状态的本人文件接口。所有入口只使用身份过滤器已绑定的 Actor，不接受目标人员标识。 */
@RestController
@RequestMapping("/api/v1/files")
public final class WorkspaceFileController {
    private final UserSandbox sandbox;

    public WorkspaceFileController(UserSandbox sandbox) {
        this.sandbox = sandbox;
    }

    private UserSandbox.Home home(HttpServletRequest request) throws IOException {
        return sandbox.home(RlzyIdentityFilter.requireIdentity(request).actor());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    WorkspaceUpload.Receipt upload(@RequestPart("file") MultipartFile file, HttpServletRequest request) throws IOException {
        return WorkspaceUpload.save(home(request), file);
    }

    @GetMapping
    JsonNode list(@RequestParam(defaultValue = "") String dir, HttpServletRequest request) throws IOException {
        return WorkspaceDocuments.listing(home(request), dir, 1, Integer.MAX_VALUE);
    }

    @GetMapping("/preview")
    JsonNode preview(@RequestParam String path, @RequestParam(required = false) String sheet,
                     @RequestParam(defaultValue = "1") int offset, @RequestParam(required = false) Integer limit,
                     HttpServletRequest request) throws IOException {
        var args = JsonNodeFactory.instance.objectNode().put("path", path).put("offset", offset);
        if (sheet != null && !sheet.isBlank()) {
            args.put("sheet", sheet);
        }
        if (limit != null) {
            args.put("limit", limit);
        }
        return WorkspaceDocuments.preview(home(request), args);
    }

    @GetMapping("/content")
    void download(@RequestParam String path, HttpServletRequest request, HttpServletResponse response) throws IOException {
        var file = WorkspaceDocuments.file(home(request), path);
        String name = UriUtils.encode(file.getFileName().toString(), StandardCharsets.UTF_8);
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + name);
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
            input.transferTo(response.getOutputStream());
        }
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@RequestParam String path, HttpServletRequest request) throws IOException {
        home(request).softDelete(path);
    }
}
