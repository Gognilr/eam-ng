package com.plant.eam.file.web;

import com.plant.eam.file.api.FileApi;
import com.plant.eam.file.api.FileInfo;
import com.plant.eam.file.api.FilePayload;
import com.plant.eam.file.app.FileRangePayload;
import com.plant.eam.file.app.FileRangeService;
import java.util.UUID;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/file/files")
public class FileController {

    private final FileApi fileApi;
    private final FileRangeService fileRangeService;

    public FileController(FileApi fileApi, FileRangeService fileRangeService) {
        this.fileApi = fileApi;
        this.fileRangeService = fileRangeService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("isAuthenticated()")
    public FileInfo upload(
            @RequestParam("file") MultipartFile file, @RequestParam("category") String category) {
        return fileApi.upload(file, category);
    }

    @GetMapping("/{id}/content")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ByteArrayResource> content(
            @PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String range) {
        if (range == null) {
            return response(fileApi.content(id, false), true, HttpStatus.OK, null);
        }
        FileRangePayload selected = fileRangeService.content(id, range);
        return response(
                selected.payload(), true, HttpStatus.PARTIAL_CONTENT, selected.contentRange());
    }

    @GetMapping("/{id}/thumbnail")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ByteArrayResource> thumbnail(@PathVariable UUID id) {
        return response(fileApi.content(id, true), false, HttpStatus.OK, null);
    }

    private static ResponseEntity<ByteArrayResource> response(
            FilePayload payload, boolean attachment, HttpStatus status, String contentRange) {
        MediaType type = MediaType.parseMediaType(payload.mimeType());
        ContentDisposition disposition =
                (attachment ? ContentDisposition.attachment() : ContentDisposition.inline())
                        .filename(payload.fileName(), java.nio.charset.StandardCharsets.UTF_8)
                        .build();
        ResponseEntity.BodyBuilder response =
                ResponseEntity.status(status)
                        .contentType(type)
                        .cacheControl(CacheControl.noCache())
                        .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                        .contentLength(payload.content().length)
                        .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString());
        if (contentRange != null) {
            response.header(HttpHeaders.CONTENT_RANGE, contentRange);
        }
        return response.body(new ByteArrayResource(payload.content()));
    }
}
