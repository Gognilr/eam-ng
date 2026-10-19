package com.plant.eam.file.api;

import java.util.List;
import java.util.UUID;
import org.springframework.web.multipart.MultipartFile;

public interface FileApi {
    FileInfo upload(MultipartFile file, String category);

    void attach(UUID fileId, String docType, UUID docId, String category);

    List<FileInfo> forDocument(String docType, UUID docId);

    FilePayload content(UUID fileId, boolean thumbnail);

    /** 仅读取当前上传人的未绑定临时文件。 */
    FilePayload uploaded(UUID fileId);

    /** 由私有任务提供方验证对象权限，仍要求当前上传人的临时文件。 */
    void attachPrivate(UUID fileId, String docType, UUID ownerId, String category);
}
