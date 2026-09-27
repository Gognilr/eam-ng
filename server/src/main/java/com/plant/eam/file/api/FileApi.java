package com.plant.eam.file.api;

import java.util.List;
import java.util.UUID;
import org.springframework.web.multipart.MultipartFile;

public interface FileApi {
    FileInfo upload(MultipartFile file, String category);

    void attach(UUID fileId, String docType, UUID docId, String category);

    List<FileInfo> forDocument(String docType, UUID docId);

    FilePayload content(UUID fileId, boolean thumbnail);
}
