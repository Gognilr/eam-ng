package com.plant.eam.permit.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class PermitSigning
        implements com.plant.eam.audit.spi.HistoricalSignableContentProvider,
                com.plant.eam.file.spi.BusinessFileOwnerProvider {
    private final JdbcTemplate db;
    private final DataScopeChecker access;
    private final CurrentUserApi current;
    private final PermissionApi rights;
    private final ObjectMapper json;
    private final ObjectProvider<SignatureApi> signatures;

    public PermitSigning(
            JdbcTemplate db,
            DataScopeChecker access,
            CurrentUserApi current,
            PermissionApi rights,
            ObjectMapper json,
            ObjectProvider<SignatureApi> signatures) {
        this.db = db;
        this.access = access;
        this.current = current;
        this.rights = rights;
        this.json = json;
        this.signatures = signatures;
    }

    public String docType() {
        return "PERMIT";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        "select owner_org_id,specialty_code,domain_code from permit.permit where id=?",
                        (r, n) ->
                                new DocumentScope(
                                        Set.of(r.getObject(1, UUID.class)),
                                        r.getString(2),
                                        r.getString(3),
                                        true,
                                        true,
                                        true),
                        id)
                .stream()
                .findFirst();
    }

    private boolean bound(UUID id) {
        return db
                .query(
                        "select equipment_id,location_id,order_id from permit.permit where id=?",
                        (r, n) ->
                                access.canRead("EQUIPMENT", r.getObject(1, UUID.class))
                                        && access.canRead(
                                                "ASSET_LOCATION", r.getObject(2, UUID.class))
                                        && access.canRead("WO", r.getObject(3, UUID.class)),
                        id)
                .stream()
                .findFirst()
                .orElse(false);
    }

    private record Pending(UUID actor, UUID doc, String purpose, JsonNode content)
            implements TransactionSynchronization {}

    private JsonNode pending(UUID id, String purpose) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return null;
        return TransactionSynchronizationManager.getSynchronizations().stream()
                .filter(Pending.class::isInstance)
                .map(Pending.class::cast)
                .filter(
                        p ->
                                id.equals(p.doc())
                                        && p.purpose().equals(purpose)
                                        && current.current().id().equals(p.actor()))
                .map(Pending::content)
                .findFirst()
                .orElse(null);
    }

    public JsonNode signableContent(UUID id, String purpose) {
        return pending(id, purpose);
    }

    public void requireSigningAllowed(UUID id, String purpose) {
        access.requireWrite(docType(), id);
        if (!bound(id) || pending(id, purpose) == null)
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    public JsonNode signedContent(UUID id, String purpose, UUID signature) {
        access.requireRead(docType(), id);
        if (!bound(id)) throw new BizException(CommonErrors.NOT_FOUND);
        return db
                .query(
                        "select snapshot from permit.entry where doc_id=? and signature_id=? and snapshot->>'purpose'=?",
                        (r, n) -> json.readTree(r.getString(1)),
                        id,
                        signature,
                        purpose)
                .stream()
                .findFirst()
                .orElse(null);
    }

    JsonNode prepare(UUID id, String purpose, Object original) {
        var snapshot =
                json.valueToTree(
                        Map.of(
                                "purpose",
                                purpose,
                                "original",
                                original,
                                "device",
                                current.current().deviceId(),
                                "actor",
                                current.current().id(),
                                "document",
                                id));
        TransactionSynchronizationManager.registerSynchronization(
                new Pending(current.current().id(), id, purpose, snapshot));
        return snapshot;
    }

    UUID employee(UUID id, String purpose, String pin) {
        if (pin == null || pin.isBlank()) throw new BizException(CommonErrors.ACCESS_DENIED);
        return Objects.requireNonNull(
                signatures
                        .getObject()
                        .sign(
                                new SignRequest(
                                        docType(), id, purpose, "PIN", pin, null, null, null,
                                        true)));
    }

    boolean verified(UUID id, UUID actor, UUID field) {
        if (id == null) return false;
        var s = signatures.getObject().verify(id);
        return s.valid()
                && (field == null
                        ? "REAUTH_INK".equals(s.level()) && actor.equals(s.signerUserId())
                        : "FIELD_INK".equals(s.level())
                                && actor.equals(s.witnessUserId())
                                && field.equals(s.signerFieldPersonId()));
    }

    public boolean canRead(UUID actor, UUID id) {
        return actor.equals(current.current().id())
                && rights.has(actor, "permit:permit:view")
                && access.canRead(docType(), id)
                && bound(id);
    }

    public UUID requireWrite(UUID actor, UUID id) {
        access.requireWrite(docType(), id);
        if (!canRead(actor, id) || pending(id, "PERMIT_FIELD") == null)
            throw new BizException(CommonErrors.NOT_FOUND);
        return actor;
    }
}
