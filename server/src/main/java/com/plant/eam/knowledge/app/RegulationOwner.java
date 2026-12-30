package com.plant.eam.knowledge.app;

import com.plant.eam.file.spi.PrivateFileOwnerProvider;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

@org.springframework.stereotype.Component
class RegulationOwner implements PrivateFileOwnerProvider {
    private final ObjectProvider<LibraryAccess> access;
    private final JdbcTemplate db;

    RegulationOwner(ObjectProvider<LibraryAccess> access, JdbcTemplate db) {
        this.access = access;
        this.db = db;
    }

    public String docType() {
        return "KB_REGULATION";
    }

    public boolean canAccess(UUID user, UUID id) {
        return user.equals(access.getObject().actor())
                && !db.queryForList(
                                "select id from knowledge.regulation where id=?", UUID.class, id)
                        .isEmpty();
    }
}
