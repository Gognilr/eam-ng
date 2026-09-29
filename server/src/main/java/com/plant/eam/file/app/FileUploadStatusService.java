package com.plant.eam.file.app;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class FileUploadStatusService {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    FileUploadStatusService(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void markFailed(UUID fileId, UUID operatorId) {
        jdbcTemplate.update(
                "update sys.file_upload set status = 'FAILED', updated_at = ?, updated_by = ?, version = version + 1 where file_id = ? and status = 'UPLOADING'",
                OffsetDateTime.now(clock),
                operatorId,
                fileId);
    }
}
