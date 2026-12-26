package com.plant.eam.file.api;

import java.util.UUID;

/** Q-669 仅开发测试示例。只回答本人本机的照片是否完成且与原件摘要一致。 */
public interface MobilePhotoCheck {
    boolean matches(UUID fileId, String sha256);
}
