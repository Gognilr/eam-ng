package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.moc.api.MocModel.MocDraft;
import com.plant.eam.moc.spi.MocOrigin;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class EngineeringOrigin implements MocOrigin {
    private final ProjectStore s;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public EngineeringOrigin(ProjectStore s, JdbcTemplate db, ObjectMapper json) {
        this.s = s;
        this.db = db;
        this.json = json;
    }

    public String type() {
        return "PROJECT";
    }

    public Original lock(UUID id, int version) {
        var f = s.raw(id, true);
        expect(
                "DESIGN".equals(f.status)
                        && f.settings.needsMoc()
                        && f.version == version
                        && f.moc == null);
        String content = f.necessity;
        var d =
                new MocDraft(
                        f.equipment,
                        f.location,
                        "EQUIPMENT",
                        f.title,
                        content,
                        f.necessity,
                        false,
                        false,
                        null,
                        false,
                        false,
                        List.of());
        return new Original(d, f.applicant, f.owner, f.specialty, f.domain);
    }
}
