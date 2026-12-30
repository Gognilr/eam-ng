package com.plant.eam.audit.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.audit.domain.AuditErrors;
import com.plant.eam.audit.spi.*;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class SignatureService implements SignatureApi {
    private final JdbcTemplate jdbc;
    private final Ids ids;
    private final Clock clock;
    private final SignatureIdentityPort identity;
    private final SignatureScopePort scope;
    private final List<SignableContentProvider> contents;
    private final List<FieldSignatureIdentityPort> field;
    private final List<SignatureTerminalPort> terminals;
    private final SignatureFilePort files;
    private final SignatureSamplePort samples;
    private final AuditApi audit;
    private final ObjectMapper json;

    public SignatureService(
            JdbcTemplate jdbc,
            Ids ids,
            Clock clock,
            SignatureIdentityPort identity,
            SignatureScopePort scope,
            List<SignableContentProvider> contents,
            List<FieldSignatureIdentityPort> field,
            List<SignatureTerminalPort> terminals,
            SignatureFilePort files,
            SignatureSamplePort samples,
            AuditApi audit,
            ObjectMapper json) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.clock = clock;
        this.identity = identity;
        this.scope = scope;
        this.contents = contents;
        this.field = field;
        this.terminals = terminals;
        this.files = files;
        this.samples = samples;
        this.audit = audit;
        this.json = json;
    }

    @Override
    @Transactional
    public UUID sign(SignRequest request) {
        if (request.docType() == null || request.docId() == null || request.purpose() == null)
            throw new IllegalArgumentException("签名单据及用途必填");
        var actor = identity.current();
        if (actor == null || actor.userId() == null)
            throw new BizException(AuditErrors.IDENTITY_REJECTED);
        scope.requireWrite(request.docType(), request.docId());
        var provider = provider(request.docType());
        provider.requireSigningAllowed(request.docId(), request.purpose());
        Policy policy = policy(request.docType(), request.purpose());
        boolean isField = "PASS_QR".equals(request.authMethod());
        if (!isField && "SESSION".equals(policy.level())) return null;
        UUID device = null;
        FieldSignatureIdentityPort.Person fieldPerson = null;
        if (isField) {
            if (request.passProof() == null || request.passProof().isBlank() || field.size() != 1)
                throw new BizException(AuditErrors.IDENTITY_REJECTED);
            fieldPerson = field.getFirst().verifyPass(request.passProof());
            if (fieldPerson == null || fieldPerson.id() == null || fieldPerson.name() == null)
                throw new BizException(AuditErrors.IDENTITY_REJECTED);
        } else if ("PASSWORD".equals(request.authMethod())) {
            if (request.credential() == null || !identity.verifyPassword(request.credential()))
                throw new BizException(AuditErrors.IDENTITY_REJECTED);
        } else {
            if (!Set.of("PIN", "QR_PIN", "CARD_PIN")
                            .contains(request.authMethod() == null ? "" : request.authMethod())
                    || terminals.size() != 1) throw new BizException(AuditErrors.IDENTITY_REJECTED);
            device =
                    terminals
                            .getFirst()
                            .verifyCurrentUser(
                                    request.authMethod(), request.credential(), actor.userId());
            if (device == null) throw new BizException(AuditErrors.IDENTITY_REJECTED);
        }
        String level = isField ? "FIELD_INK" : policy.level();
        SignatureFilePort.Ink ink = null;
        String source = null;
        if (isField || "REAUTH_INK".equals(level)) {
            if (request.useSample()) {
                if (isField
                        || !policy.allowSample()
                        || actor.personId() == null
                        || request.imageFileId() != null
                        || request.inkDataFileId() != null)
                    throw new BizException(AuditErrors.INK_REQUIRED);
                UUID sample = samples.current(actor.personId());
                if (sample == null) throw new BizException(AuditErrors.INK_REQUIRED);
                ink =
                        files.bindSample(
                                sample, actor.personId(), request.docType(), request.docId());
                source = "SAMPLE";
            } else {
                if (request.imageFileId() == null || request.inkDataFileId() == null)
                    throw new BizException(AuditErrors.INK_REQUIRED);
                ink =
                        files.bindLive(
                                request.imageFileId(),
                                request.inkDataFileId(),
                                request.docType(),
                                request.docId());
                source = "LIVE";
            }
            if (ink == null
                    || ink.imageId() == null
                    || ("LIVE".equals(source) && (ink.dataId() == null || ink.sha256() == null)))
                throw new BizException(AuditErrors.INK_REQUIRED);
        } else if (request.useSample()
                || request.imageFileId() != null
                || request.inkDataFileId() != null)
            throw new BizException(AuditErrors.INK_REQUIRED);
        var content = provider.signableContent(request.docId(), request.purpose());
        if (content == null) throw new BizException(AuditErrors.CONTENT_UNAVAILABLE);
        String hash = SignatureHashes.hash(json, content);
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update(
                "insert into sys.aud_signature (id, signer_kind, signer_user_id, signer_field_person_id, signer_name, auth_method, image_file_id, ink_data_file_id, ink_sha256, ink_source, level, witness_user_id, doc_type, doc_id, purpose, statement, content_hash, signed_at, received_at, device_id) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id,
                isField ? "FIELD_PERSON" : "USER",
                isField ? null : actor.userId(),
                isField ? fieldPerson.id() : null,
                isField ? fieldPerson.name() : actor.name(),
                request.authMethod(),
                ink == null ? null : ink.imageId(),
                ink == null ? null : ink.dataId(),
                ink == null ? null : ink.sha256(),
                source,
                level,
                isField ? actor.userId() : null,
                request.docType(),
                request.docId(),
                request.purpose(),
                policy.statement(),
                hash,
                now,
                now,
                device);
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "audit.signature.sign",
                        "audit",
                        request.docType(),
                        request.docId(),
                        actor.userId(),
                        null,
                        "完成电子签名",
                        Map.of("signatureId", id, "purpose", request.purpose())));
        return id;
    }

    @Override
    @Transactional(readOnly = true)
    public SignatureStatus verify(UUID id) {
        var rows =
                jdbc.query(
                        "select * from sys.aud_signature where id = ?",
                        (rs, n) ->
                                new Stored(
                                        new SignatureStatus(
                                                rs.getObject("id", UUID.class),
                                                rs.getString("signer_kind"),
                                                rs.getObject("signer_user_id", UUID.class),
                                                rs.getObject("signer_field_person_id", UUID.class),
                                                rs.getString("signer_name"),
                                                rs.getObject("witness_user_id", UUID.class),
                                                rs.getString("auth_method"),
                                                rs.getString("level"),
                                                rs.getString("ink_source"),
                                                rs.getObject("image_file_id", UUID.class),
                                                rs.getObject("ink_data_file_id", UUID.class),
                                                rs.getString("purpose"),
                                                rs.getString("statement"),
                                                rs.getObject("signed_at", OffsetDateTime.class),
                                                false),
                                        rs.getString("doc_type"),
                                        rs.getObject("doc_id", UUID.class),
                                        rs.getString("content_hash"),
                                        rs.getString("ink_sha256")),
                        id);
        if (rows.isEmpty()) throw new BizException(AuditErrors.NOT_FOUND);
        var row = rows.getFirst();
        scope.requireRead(row.docType(), row.docId());
        var s = row.status();
        var available = contents.stream().filter(p -> row.docType().equals(p.docType())).toList();
        boolean valid = false;
        if (available.size() == 1) {
            var content =
                    available.getFirst()
                                    instanceof
                                    com.plant.eam.audit.spi.HistoricalSignableContentProvider
                                            historical
                            ? historical.signedContent(row.docId(), s.purpose(), id)
                            : available.getFirst().signableContent(row.docId(), s.purpose());
            valid =
                    content != null
                            && Objects.equals(
                                    row.contentHash().strip(), SignatureHashes.hash(json, content));
            if (s.inkDataFileId() != null)
                valid =
                        valid
                                && Objects.equals(
                                        row.inkHash().strip(), files.inkHash(s.inkDataFileId()));
        }
        return new SignatureStatus(
                s.id(),
                s.signerKind(),
                s.signerUserId(),
                s.signerFieldPersonId(),
                s.signerName(),
                s.witnessUserId(),
                s.authMethod(),
                s.level(),
                s.inkSource(),
                s.imageFileId(),
                s.inkDataFileId(),
                s.purpose(),
                s.statement(),
                s.signedAt(),
                valid);
    }

    @Transactional(readOnly = true)
    public List<SignatureStatus> forDocument(String type, UUID id) {
        scope.requireRead(type, id);
        return jdbc
                .query(
                        "select id from sys.aud_signature where doc_type = ? and doc_id = ? order by signed_at,id",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        type,
                        id)
                .stream()
                .map(this::verify)
                .toList();
    }

    @Transactional
    public void replaceOwnSample(UUID imageId, String password) {
        var actor = identity.current();
        if (actor == null
                || actor.personId() == null
                || password == null
                || !identity.verifyPassword(password))
            throw new BizException(AuditErrors.IDENTITY_REJECTED);
        files.bindOwnSample(imageId, actor.personId());
        samples.replace(actor.personId(), imageId);
        audit.log(
                new AuditCommand(
                        "CONFIG",
                        "audit.signature-sample.replace",
                        "audit",
                        "ORG_PERSON",
                        actor.personId(),
                        actor.userId(),
                        null,
                        "本人重签签名样",
                        Map.of("imageFileId", imageId)));
    }

    @Transactional(readOnly = true)
    public UUID ownSample() {
        var actor = identity.current();
        if (actor == null || actor.personId() == null)
            throw new BizException(AuditErrors.NOT_FOUND);
        return samples.current(actor.personId());
    }

    private SignableContentProvider provider(String type) {
        var found = contents.stream().filter(p -> type.equals(p.docType())).toList();
        if (found.size() != 1) throw new BizException(AuditErrors.CONTENT_UNAVAILABLE);
        return found.getFirst();
    }

    private Policy policy(String type, String purpose) {
        return jdbc
                .query(
                        "select level,allow_sample,statement from sys.aud_signature_policy where purpose = ? and (doc_type = ? or doc_type is null) order by doc_type nulls last limit 1",
                        (rs, n) -> new Policy(rs.getString(1), rs.getBoolean(2), rs.getString(3)),
                        purpose,
                        type)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(AuditErrors.POLICY_MISSING));
    }

    private record Policy(String level, boolean allowSample, String statement) {}

    private record Stored(
            SignatureStatus status,
            String docType,
            UUID docId,
            String contentHash,
            String inkHash) {}
}
