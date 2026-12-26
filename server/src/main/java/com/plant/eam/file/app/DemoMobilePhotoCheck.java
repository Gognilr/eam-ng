package com.plant.eam.file.app;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.file.api.MobilePhotoCheck;
import com.plant.eam.iam.api.CurrentUserApi;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile({"dev", "test"})
@NoDataScope(reason = "Q-669 只核当前用户和终端的已完成临时照片，绑定仍由原单据写范围校验")
public class DemoMobilePhotoCheck implements MobilePhotoCheck {
    private final JdbcTemplate jdbc;
    private final CurrentUserApi users;

    public DemoMobilePhotoCheck(JdbcTemplate jdbc, CurrentUserApi users) {
        this.jdbc = jdbc;
        this.users = users;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean matches(UUID fileId, String sha256) {
        var actor = users.current();
        if (actor.deviceId() == null || !"SHARED".equals(actor.deviceMode())) return false;
        // P3 §3.2.1 以分片完成时已核对的原字节摘要为准，压缩后的存储摘要可能不同。
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        """
                select exists (
                    select 1 from sys.file_upload u join sys.file_object o on o.id=u.file_id
                    where u.file_id=? and u.created_by=? and u.device_id=?
                    and u.status='COMPLETE' and u.category='PHOTO' and lower(u.expected_sha256)=?
                    and o.uploader_id=u.created_by and o.device_id=u.device_id
                    and o.status='TEMP' and o.category=u.category
                    for update of o
                )
                """,
                        Boolean.class,
                        fileId,
                        actor.id(),
                        actor.deviceId(),
                        sha256));
    }
}
