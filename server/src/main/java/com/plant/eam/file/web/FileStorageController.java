package com.plant.eam.file.web;

import com.plant.eam.file.api.FileCategoryRuleCommand;
import com.plant.eam.file.api.FileCategoryRuleView;
import com.plant.eam.file.api.FileStorageStatsView;
import com.plant.eam.file.api.FileVolumeCommand;
import com.plant.eam.file.api.FileVolumeView;
import com.plant.eam.file.app.FileStorageManagementService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/file")
public class FileStorageController {

    private final FileStorageManagementService service;

    public FileStorageController(FileStorageManagementService service) {
        this.service = service;
    }

    @GetMapping("/volumes")
    @PreAuthorize("hasAuthority('ops:storage:manage')")
    public List<FileVolumeView> volumes() {
        return service.volumes();
    }

    @PostMapping("/volumes")
    @PreAuthorize("hasAuthority('ops:storage:manage')")
    @ResponseStatus(HttpStatus.CREATED)
    public FileVolumeView createVolume(@RequestBody FileVolumeCommand command) {
        return service.createVolume(command);
    }

    @PutMapping("/volumes/{code}")
    @PreAuthorize("hasAuthority('ops:storage:manage')")
    public FileVolumeView updateVolume(
            @PathVariable String code, @RequestBody FileVolumeCommand command) {
        return service.updateVolume(code, command);
    }

    @GetMapping("/category-rules")
    @PreAuthorize("hasAuthority('ops:storage:manage')")
    public List<FileCategoryRuleView> categoryRules() {
        return service.categoryRules();
    }

    @PutMapping("/category-rules/{category}")
    @PreAuthorize("hasAuthority('ops:storage:manage')")
    public FileCategoryRuleView updateCategoryRule(
            @PathVariable String category, @RequestBody FileCategoryRuleCommand command) {
        return service.updateCategoryRule(category, command);
    }

    @GetMapping("/stats")
    @PreAuthorize("hasAuthority('ops:storage:view')")
    public FileStorageStatsView stats() {
        return service.stats();
    }
}
