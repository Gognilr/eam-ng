package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.contractor.app.GateForms.*;
import com.plant.eam.contractor.domain.GateRules;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前办理人、单据属地和专业复核范围，后台动作只用锁定的原件")
public class GateReviewDesk {
    private final JdbcTemplate db;
    private final RuleEngine rules;
    private final ApprovalService approvals;
    private final ContractorAccess access;
    private final ObjectMapper json;

    public GateReviewDesk(
            JdbcTemplate db,
            RuleEngine rules,
            ApprovalService approvals,
            ContractorAccess access,
            ObjectMapper json) {
        this.db = db;
        this.rules = rules;
        this.approvals = approvals;
        this.access = access;
        this.json = json;
    }

    void cancel(UUID id) {
        for (var instance :
                db.queryForList(
                        "select instance_id from contractor.entry_review where doc_id=? and result is null for update",
                        UUID.class,
                        id)) {
            approvals.withdraw(instance);
        }
    }

    Requirement requirement(UUID id, String type) {
        String rule = "CTR_ENTRY_REQUIREMENT";
        var pin = rules.pin(List.of(rule)).get(rule);
        var out =
                rules.evaluateAndLog(
                                rule,
                                pin,
                                new Facts(Map.of("entry.type", type)),
                                GateAccess.ENTRY,
                                id)
                        .outputs();
        if (!(out.get("escortRequired") instanceof Boolean escort)
                || !(out.get("canBeWorker") instanceof Boolean worker)
                || !(out.get("noticeOnly") instanceof Boolean notice)
                || out.get("trainingLevels") == null) throw conflict();
        var levels = new TreeSet<String>();
        var data = out.get("trainingLevels");
        for (var item : data instanceof Collection<?> items ? items : List.of(data)) {
            if (!Set.of("FACTORY", "WORKSHOP", "TEAM", "NOTICE").contains(item)) throw conflict();
            levels.add(type + ":" + item);
        }
        if (levels.isEmpty() || notice && !levels.equals(Set.of(type + ":NOTICE")))
            throw conflict();
        return new Requirement(pin, levels, escort, GateRules.worker(type, worker));
    }

    void review(String type, UUID id, String stage, String rule, Map<String, Object> facts) {
        var actor = access.actor();
        var row =
                GateAccess.ENTRY.equals(type)
                        ? db.queryForMap(
                                "select doc_no,purpose as title from contractor.entry_permit where id=?",
                                id)
                        : db.queryForMap(
                                "select doc_no,reason as title from contractor.material_pass where id=?",
                                id);
        var pin = rules.pin(List.of(rule)).get(rule);
        var flow =
                rules.evaluateAndLog(rule, pin, new Facts(facts), type, id)
                        .outputs()
                        .get("flowCode");
        if (!(flow instanceof String code) || code.isBlank()) throw conflict();
        var instance =
                approvals.start(
                        new StartApproval(
                                type,
                                id,
                                (String) row.get("doc_no"),
                                (String) row.get("title"),
                                stage,
                                code,
                                facts,
                                actor));
        db.update(
                """
            insert into contractor.entry_review(doc_type,doc_id,stage,rule_id,facts,instance_id,created_by)
            values(?,?,?,?,?::jsonb,?,?)
            """,
                type,
                id,
                stage,
                pin,
                json.writeValueAsString(facts),
                instance,
                actor);
    }
}
