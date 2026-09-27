package com.plant.eam.file.web;

import com.plant.eam.file.api.FileApi;
import com.plant.eam.file.api.FileInfo;
import com.plant.eam.file.api.FilePayload;
import java.util.UUID;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/file/files")
public class FileController {

    private final FileApi fileApi;

    public FileController(FileApi fileApi) {
        this.fileApi = fileApi;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("isAuthenticated()")
    public FileInfo upload(
            @RequestParam("file") MultipartFile file, @RequestParam("category") String category) {
        return fileApi.upload(file, category);
    }

    @GetMapping("/{id}/content")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ByteArrayResource> content(@PathVariable UUID id) {
        return response(fileApi.content(id, false), true);
    }

    @GetMapping("/{id}/thumbnail")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ByteArrayResource> thumbnail(@PathVariable UUID id) {
        return response(fileApi.content(id, true), false);
    }

    private static ResponseEntity<ByteArrayResource> response(
            FilePayload payload, boolean attachment) {
        MediaType type = MediaType.parseMediaType(payload.mimeType());
        ContentDisposition disposition =
                (attachment ? ContentDisposition.attachment() : ContentDisposition.inline())
                        .filename(payload.fileName(), java.nio.charset.StandardCharsets.UTF_8)
                        .build();
        return ResponseEntity.ok()
                .contentType(type)
                .cacheControl(CacheControl.noCache())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(new ByteArrayResource(payload.content()));
    }
}
