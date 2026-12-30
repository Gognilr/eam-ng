package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.api.HazardModel.*;
import static com.plant.eam.hazard.api.PreventionModel.*;
import static com.plant.eam.hazard.app.HazardAccess.*;
import static com.plant.eam.hazard.domain.GovernanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.audit.spi.HistoricalSignableContentProvider;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

@Component
@NoDataScope(reason = "仅限本轮已核实验收人的事务内原文，历史核对按隐患原件范围")
class HazardSignatures implements HistoricalSignableContentProvider {
    private final HazardAccess access;
    private final ObjectMapper json;
    private final ObjectProvider<SignatureApi> signatures;

    HazardSignatures(
            HazardAccess access, ObjectMapper json, ObjectProvider<SignatureApi> signatures) {
        this.access = access;
        this.json = json;
        this.signatures = signatures;
    }

    record Signing(UUID id, UUID user, JsonNode content) implements TransactionSynchronization {}

    public String docType() {
        return DOC;
    }

    public JsonNode signableContent(UUID id, String purpose) {
        if (!"HAZARD_ACCEPT".equals(purpose)
                || !TransactionSynchronizationManager.isSynchronizationActive()) return null;
        return TransactionSynchronizationManager.getSynchronizations().stream()
                .filter(Signing.class::isInstance)
                .map(Signing.class::cast)
                .filter(x -> x.id().equals(id) && access.actorCurrent().userId().equals(x.user()))
                .map(Signing::content)
                .findFirst()
                .orElse(null);
    }

    public void requireSigningAllowed(UUID id, String purpose) {
        access.write(id);
        if (signableContent(id, purpose) == null) throw denied();
    }

    public JsonNode signedContent(UUID id, String purpose, UUID signature) {
        if (!"HAZARD_ACCEPT".equals(purpose) || !access.visible(access.actorCurrent(), id))
            return null;
        return access
                .db
                .query(
                        "select signed_content from hazard.governance_log where hazard_id=? and signature_id=?",
                        (r, n) -> json.readTree(r.getString(1)),
                        id,
                        signature)
                .stream()
                .findFirst()
                .orElse(null);
    }

    UUID sign(UserPrincipal actor, UUID id, JsonNode evidence, String credential) {
        if (credential == null || credential.isBlank()) throw denied();
        TransactionSynchronizationManager.registerSynchronization(
                new Signing(id, actor.userId(), evidence));
        var signed =
                signatures
                        .getObject()
                        .sign(
                                new SignRequest(
                                        DOC,
                                        id,
                                        "HAZARD_ACCEPT",
                                        actor.deviceId() == null ? "PASSWORD" : "PIN",
                                        credential,
                                        null,
                                        null,
                                        null,
                                        true));
        if (signed == null) throw denied();
        return signed;
    }
}
