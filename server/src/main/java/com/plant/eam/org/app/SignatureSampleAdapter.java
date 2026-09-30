package com.plant.eam.org.app;

import com.plant.eam.audit.spi.SignatureIdentityPort;
import com.plant.eam.audit.spi.SignatureSamplePort;
import com.plant.eam.common.api.BizException;
import com.plant.eam.org.domain.OrgErrors;
import java.time.*;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class SignatureSampleAdapter implements SignatureSamplePort {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final SignatureIdentityPort identity;

    SignatureSampleAdapter(JdbcTemplate jdbc, Clock clock, SignatureIdentityPort identity) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.identity = identity;
    }

    @Transactional(readOnly = true)
    public UUID current(UUID id) {
        requireOwnPerson(id);
        var rows =
                jdbc.query(
                        "select signature_sample_file_id from sys.org_person where id = ? and status = 'ACTIVE'",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        id);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    @Transactional
    public void replace(UUID id, UUID image) {
        var actor = requireOwnPerson(id);
        if (jdbc.update(
                        "update sys.org_person set signature_sample_file_id = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'ACTIVE'",
                        image,
                        OffsetDateTime.now(clock),
                        actor.userId(),
                        id)
                != 1) throw new BizException(OrgErrors.PERSON_NOT_FOUND);
    }

    private SignatureIdentityPort.Actor requireOwnPerson(UUID id) {
        var actor = identity.current();
        if (id == null || !id.equals(actor.personId()))
            throw new BizException(OrgErrors.PERSON_NOT_FOUND);
        return actor;
    }
}
