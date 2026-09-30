package com.plant.eam.iam.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("共用终端离线卡片摘要")
class MobileOfflineCardHasherTest {

    @Test
    @DisplayName("UID 按大写规范化并与用户独立随机盐的十六进制串拼接后计算 SHA-256")
    void hashesCanonicalUidAndHexSalt() {
        String salt = "000102030405060708090a0b0c0d0e0f";

        assertThat(MobileOfflineCardHasher.sha256("04a1", salt))
                .isEqualTo("88c8e2a6a5f4b73a68bd3404c9d8e0054fb871d1e027d38d9f0037ef55e74ab1");
        assertThat(MobileOfflineCardHasher.sha256("04A1", salt))
                .isEqualTo(MobileOfflineCardHasher.sha256("04a1", salt));
    }
}
