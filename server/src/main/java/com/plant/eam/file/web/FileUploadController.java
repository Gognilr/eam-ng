package com.plant.eam.file.web;

import com.plant.eam.file.api.FileInfo;
import com.plant.eam.file.api.FileUploadInitRequest;
import com.plant.eam.file.api.FileUploadSessionView;
import com.plant.eam.file.app.FileUploadService;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/api/v1/file/uploads", "/mapi/v1/file/uploads"})
public class FileUploadController {

    private final FileUploadService fileUploadService;

    public FileUploadController(FileUploadService fileUploadService) {
        this.fileUploadService = fileUploadService;
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public FileUploadSessionView initialize(@RequestBody FileUploadInitRequest request) {
        return fileUploadService.initialize(request);
    }

    @PutMapping(
            path = "/{fileId}/chunks/{number}",
            consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> putChunk(
            @PathVariable UUID fileId, @PathVariable int number, @RequestBody byte[] content) {
        fileUploadService.putChunk(fileId, number, content);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{fileId}/complete")
    @PreAuthorize("isAuthenticated()")
    public FileInfo complete(@PathVariable UUID fileId) {
        return fileUploadService.complete(fileId);
    }
}
