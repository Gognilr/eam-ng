package com.plant.eam.knowledge.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.search.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "授权重建与按发布范围逐件实时复核，PUBLIC 只允许进入检索候选")
public class LibraryIndex implements com.plant.eam.search.spi.BatchSearchSourceProvider {
    private final JdbcTemplate db;
    private final ObjectProvider<LibraryAccess> access;
    private final PermissionApi rights;
    private final CurrentUserApi current;

    public LibraryIndex(
            JdbcTemplate db,
            ObjectProvider<LibraryAccess> access,
            PermissionApi rights,
            CurrentUserApi current) {
        this.db = db;
        this.access = access;
        this.rights = rights;
        this.current = current;
    }

    public String docType() {
        return "KB_DOC";
    }

    public SearchGroup group() {
        return SearchGroup.DOCUMENT;
    }

    public Optional<String> detailRoute(UUID id) {
        return Optional.of("/knowledge/documents/" + id);
    }

    public Collection<SearchDocument> documents() {
        var u = current.current();
        if (!rights.has(u.id(), "sys:search:admin"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return load(null);
    }

    List<SearchDocument> load(Set<UUID> ids) {
        return db.query(
                """
            select id,title,body,extracted,updated_at from knowledge.document_version
            where status in ('PUBLISHED','ABOLISH_PENDING') and effective<=?
            and (? or id=any(?::uuid[]))
            """,
                (r, n) ->
                        new SearchDocument(
                                docType(),
                                r.getObject(1, UUID.class),
                                r.getString(2),
                                r.getString(3) + " " + r.getString(4),
                                null,
                                null,
                                null,
                                "PUBLIC",
                                r.getObject(5, OffsetDateTime.class)),
                access.getObject().today(),
                ids == null,
                ids == null
                        ? "{}"
                        : ids.stream()
                                .map(UUID::toString)
                                .collect(java.util.stream.Collectors.joining(",", "{", "}")));
    }

    public Map<UUID, SearchDocument> readableDocuments(UUID actor, Set<UUID> ids) {
        var gate = access.getObject();
        if (!gate.actor().equals(actor) || ids.isEmpty()) return Map.of();
        var result = new HashMap<UUID, SearchDocument>();
        for (var row : load(ids))
            if (gate.readable(actor, row.docId(), false)) result.put(row.docId(), row);
        return result;
    }
}
