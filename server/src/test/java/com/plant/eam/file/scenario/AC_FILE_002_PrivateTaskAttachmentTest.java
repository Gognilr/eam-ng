package com.plant.eam.file.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.file.api.FileApi;
import com.plant.eam.file.spi.PrivateFileOwnerProvider;
import com.plant.eam.support.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@DemoIntegrationTest
class AC_FILE_002_PrivateTaskAttachmentTest extends DemoScenarioSupport {
    @Autowired FileApi files;

    @MockitoBean(name = "controlledPrivateTaskOwner")
    PrivateFileOwnerProvider owner;

    @Test
    @DisplayName("AC-FILE-002 私有任务附件保留内容去重和上传人校验，未知对象及其他人不能读写")
    void privateTaskReferencesNeverGrantOtherUsersAccess() throws Exception {
        var users = createDemoUsers();
        var session = login(users.authorUsername(), users.authorPassword());
        var other = login(users.approverUsername(), users.approverPassword());
        UUID task = UUID.randomUUID();
        when(owner.docType()).thenReturn("CONTROLLED_PRIVATE_TASK");
        try (var out = new ByteArrayOutputStream()) {
            ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", out);
            SecurityContextHolder.setContext(
                    (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
            var first =
                    files.upload(
                            new MockMultipartFile(
                                    "file", "controlled.png", "image/png", out.toByteArray()),
                            "PHOTO");
            assertThat(files.uploaded(first.id()).content()).isNotEmpty();
            assertThatThrownBy(() -> files.attachPrivate(first.id(), "UNKNOWN_TASK", task, "PHOTO"))
                    .hasMessageContaining("不存在");
            when(owner.canAccess(users.authorUserId(), task)).thenReturn(true);
            files.attachPrivate(first.id(), "CONTROLLED_PRIVATE_TASK", task, "PHOTO");
            assertThat(files.content(first.id(), false).content()).isNotEmpty();
            assertThatThrownBy(() -> files.uploaded(first.id())).hasMessageContaining("不存在");
            SecurityContextHolder.setContext(
                    (SecurityContext) other.getAttribute("SPRING_SECURITY_CONTEXT"));
            assertThatThrownBy(() -> files.content(first.id(), false)).hasMessageContaining("不存在");
            assertThatThrownBy(
                            () ->
                                    files.attachPrivate(
                                            first.id(), "CONTROLLED_PRIVATE_TASK", task, "PHOTO"))
                    .hasMessageContaining("不存在");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
