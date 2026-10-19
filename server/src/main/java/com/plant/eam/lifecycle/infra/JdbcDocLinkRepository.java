package com.plant.eam.lifecycle.infra;

import com.plant.eam.lifecycle.api.DocLink;
import com.plant.eam.lifecycle.api.DocRef;
import com.plant.eam.lifecycle.api.LinkType;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcDocLinkRepository {

    private static final String COLUMNS =
            "id, from_type, from_id, from_no, to_type, to_id, to_no, link_type, created_at, created_by";

    private final JdbcTemplate jdbcTemplate;

    public JdbcDocLinkRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean docTypeExists(String code) {
        Boolean exists =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.lc_doc_type where code = ? and deprecated = false)",
                        Boolean.class,
                        code);
        return Boolean.TRUE.equals(exists);
    }

    public boolean insert(DocLink link) {
        return jdbcTemplate.update(
                        """
                                insert into sys.lc_doc_link
                                    (id, from_type, from_id, from_no, to_type, to_id, to_no, link_type, created_at, created_by)
                                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                on conflict (from_type, from_id, to_type, to_id, link_type) do nothing
                                """,
                        link.id(),
                        link.from().docType(),
                        link.from().docId(),
                        link.from().docNo(),
                        link.to().docType(),
                        link.to().docId(),
                        link.to().docNo(),
                        link.linkType().name(),
                        link.createdAt(),
                        link.createdBy())
                == 1;
    }

    public Optional<DocLink> find(UUID id) {
        List<DocLink> rows =
                jdbcTemplate.query(
                        """
                                select id, from_type, from_id, from_no, to_type, to_id, to_no, link_type,
                                       created_at, created_by
                                from sys.lc_doc_link where id = ?
                                """,
                        JdbcDocLinkRepository::mapLink,
                        id);
        return rows.stream().findFirst();
    }

    public List<DocLink> from(String docType, UUID docId) {
        return jdbcTemplate.query(
                """
                        select id, from_type, from_id, from_no, to_type, to_id, to_no, link_type, created_at, created_by
                        from sys.lc_doc_link
                        where from_type = ? and from_id = ?
                        order by created_at, id
                        """,
                JdbcDocLinkRepository::mapLink,
                docType,
                docId);
    }

    public List<DocLink> to(String docType, UUID docId) {
        return jdbcTemplate.query(
                """
                        select id, from_type, from_id, from_no, to_type, to_id, to_no, link_type, created_at, created_by
                        from sys.lc_doc_link
                        where to_type = ? and to_id = ?
                        order by created_at, id
                        """,
                JdbcDocLinkRepository::mapLink,
                docType,
                docId);
    }

    public boolean archive(DocLink link, OffsetDateTime removedAt, UUID removedBy, String reason) {
        int inserted =
                jdbcTemplate.update(
                        """
                                insert into sys.lc_doc_link_removed
                                    (id, from_type, from_id, from_no, to_type, to_id, to_no, link_type,
                                     created_at, created_by, removed_at, removed_by, reason)
                                select id, from_type, from_id, from_no, to_type, to_id, to_no, link_type,
                                       created_at, created_by, ?, ?, ?
                                from sys.lc_doc_link
                                where id = ?
                                """,
                        removedAt,
                        removedBy,
                        reason,
                        link.id());
        if (inserted != 1) return false;
        return jdbcTemplate.update("delete from sys.lc_doc_link where id = ?", link.id()) == 1;
    }

    private static DocLink mapLink(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new DocLink(
                rs.getObject("id", UUID.class),
                new DocRef(
                        rs.getString("from_type"),
                        rs.getObject("from_id", UUID.class),
                        rs.getString("from_no")),
                new DocRef(
                        rs.getString("to_type"),
                        rs.getObject("to_id", UUID.class),
                        rs.getString("to_no")),
                LinkType.valueOf(rs.getString("link_type")),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("created_by", UUID.class));
    }
}
