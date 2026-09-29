package com.plant.eam.file.web;

import com.plant.eam.file.api.FileArchiveJobCommand;
import com.plant.eam.file.api.FileArchiveJobView;
import com.plant.eam.file.app.FileArchiveService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/file/archive-jobs")
public class FileArchiveController {

    private final FileArchiveService service;

    public FileArchiveController(FileArchiveService service) {
        this.service = service;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('ops:storage:manage')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public FileArchiveJobView create(@RequestBody FileArchiveJobCommand command) {
        return service.create(command);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('ops:storage:manage')")
    public FileArchiveJobView job(@PathVariable UUID id) {
        return service.job(id);
    }
}
