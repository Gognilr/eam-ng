package com.plant.eam.print.app;

import com.plant.eam.print.api.*;
import com.plant.eam.print.infra.OfflinePdfRenderer;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class ArchivePdf implements ArchivePdfApi {
    private final PrintApi print;
    private final OfflinePdfRenderer renderer;
    private final org.springframework.jdbc.core.JdbcTemplate db;

    ArchivePdf(
            PrintApi print,
            OfflinePdfRenderer renderer,
            org.springframework.jdbc.core.JdbcTemplate db) {
        this.print = print;
        this.renderer = renderer;
        this.db = db;
    }

    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Rendered renderPublished(String code, UUID docId) {
        // 归档专用同名单据模板。固定模板与其发布版本直到业务归档提交。
        var versions =
                db.queryForList(
                        """
            select v.id from sys.prt_template t join sys.prt_template_version v
              on v.template_id=t.id and t.current_version_id=v.id
            where t.code=? and t.doc_type=? and t.enabled and v.status='PUBLISHED'
              and v.published_at is not null and length(trim(v.html))>0 for share of t,v
            """,
                        UUID.class,
                        code,
                        code);
        if (versions.size() != 1)
            throw new com.plant.eam.common.api.BizException(
                    com.plant.eam.common.CommonErrors.NOT_FOUND);
        var model = print.model(code, docId);
        if (!versions.getFirst().equals(model.versionId()))
            throw new com.plant.eam.common.api.BizException(
                    com.plant.eam.common.CommonErrors.VERSION_CONFLICT);
        return new Rendered(model.versionId(), renderer.render(List.of(model)));
    }
}
