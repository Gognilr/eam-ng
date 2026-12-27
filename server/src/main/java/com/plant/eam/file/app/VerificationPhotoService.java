package com.plant.eam.file.app;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.file.api.VerificationPhotoApi;
import com.plant.eam.iam.api.CurrentUserApi;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@NoDataScope(reason = "Q-692 仅核本人本机分片及明确单据的原照片引用，不返回文件或上传人资料")
public class VerificationPhotoService implements VerificationPhotoApi {
    private final JdbcTemplate jdbc;
    private final CurrentUserApi users;

    public VerificationPhotoService(JdbcTemplate jdbc, CurrentUserApi users) {
        this.jdbc = jdbc;
        this.users = users;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean temporary(UUID fileId, String sha256) {
        var actor = users.current();
        if (actor.deviceId() == null) return false;
        // 原摘要由完成分片时核实，压缩后的存储摘要不可代替原始字节。
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        """
            select exists (
              select 1 from sys.file_upload u join sys.file_object o on o.id=u.file_id
              join sys.file_blob b on b.id=o.blob_id
              where u.file_id=? and u.created_by=? and u.device_id=? and u.status='COMPLETE'
                and u.category='PHOTO' and lower(u.expected_sha256)=?
                and o.uploader_id=u.created_by and o.device_id=u.device_id
                and o.category=u.category and o.status='TEMP' and b.mime_type like 'image/%'
                and not exists (select 1 from sys.file_ref r where r.file_id=u.file_id)
              for update of o
            )
            """,
                        Boolean.class, fileId, actor.id(), actor.deviceId(), sha256));
    }

    @Override
    public boolean bound(UUID document, UUID uploader, UUID device, Map<UUID, String> expected) {
        var rows =
                jdbc.query(
                        """
           select r.file_id,case when not r.removed and r.category='PHOTO' and o.category=r.category
             and o.status='ACTIVE' and b.mime_type like 'image/%' and u.category=o.category and u.status='COMPLETE'
             and o.uploader_id=? and u.created_by=o.uploader_id and o.device_id=? and u.device_id=o.device_id
             and not exists(select 1 from sys.file_ref x where x.file_id=r.file_id and x.id<>r.id)
             then lower(u.expected_sha256) end digest
           from sys.file_ref r left join sys.file_object o on o.id=r.file_id
           left join sys.file_upload u on u.file_id=r.file_id left join sys.file_blob b on b.id=o.blob_id
           where r.doc_type='ASSET_VERIFY' and r.doc_id=?
           """,
                        (rs, n) ->
                                expected.containsKey(rs.getObject(1, UUID.class))
                                        && expected.get(rs.getObject(1, UUID.class))
                                                .equals(rs.getString(2)),
                        uploader,
                        device,
                        document);
        return rows.size() == expected.size() && rows.stream().allMatch(Boolean.TRUE::equals);
    }
}
