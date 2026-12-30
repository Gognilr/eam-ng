package com.plant.eam.knowledge.app;

import static com.plant.eam.knowledge.app.LibraryAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.ClassificationApi;
import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.*;
import com.plant.eam.knowledge.api.ReadCampaignApi.Audience;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.search.api.SourceTextApi;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "文档按发布范围或同单位原编制人、设备可读性过滤。法规按已认证员工开放，维护另核权限")
public class ControlledLibrary implements DocumentQueryApi, CoursewareApi {
    private final JdbcTemplate db;
    private final LibraryAccess access;
    private final ObjectMapper json;
    private final FileApi files;
    private final SourceTextApi text;
    private final RuleEngine rules;
    private final ApprovalService approval;
    private final EquipmentApi equipment;
    private final ClassificationApi classes;
    private final ObjectProvider<BuildProperties> build;

    public ControlledLibrary(
            JdbcTemplate db,
            LibraryAccess access,
            ObjectMapper json,
            FileApi files,
            SourceTextApi text,
            RuleEngine rules,
            ApprovalService approval,
            EquipmentApi equipment,
            ClassificationApi classes,
            ObjectProvider<BuildProperties> build) {
        this.db = db;
        this.access = access;
        this.json = json;
        this.files = files;
        this.text = text;
        this.rules = rules;
        this.approval = approval;
        this.equipment = equipment;
        this.classes = classes;
        this.build = build;
    }

    public record Draft(
            @NotBlank @Size(max = 60) String number,
            @NotBlank String category,
            @NotBlank @Size(max = 200) String title,
            @NotBlank String body,
            @NotBlank String changeNote,
            @NotNull LocalDate effective,
            @Positive Integer reviewDays,
            @NotNull Audience audience,
            UUID fileId,
            UUID regulationId,
            UUID equipmentId,
            UUID classId,
            UUID previousId,
            UUID posterId) {}

    public record Edition(
            UUID id,
            String number,
            int revision,
            String category,
            String title,
            String body,
            String changeNote,
            LocalDate effective,
            LocalDate reviewDue,
            Audience audience,
            UUID fileId,
            String mime,
            UUID regulationId,
            UUID equipmentId,
            UUID classId,
            String status,
            int version,
            UUID posterId,
            List<String> availableActions) {}

    public record Category(@NotBlank String code, @NotBlank String name, String parentCode) {}

    public record Statute(
            @NotBlank String number,
            @NotBlank String title,
            @NotBlank String issuer,
            @NotBlank String kind,
            LocalDate effective,
            String specialty,
            UUID fileId) {}

    public record Binding(
            @NotBlank @Size(max = 120) String page,
            @NotNull UUID documentId,
            UUID roleId,
            Boolean disabled) {}

    public record Change(@NotNull Integer version, UUID replacement) {}

    public record Regulation(
            UUID id,
            String number,
            String title,
            String issuer,
            String kind,
            LocalDate effective,
            String specialty,
            UUID fileId,
            String status,
            UUID replacement,
            int version,
            List<String> availableActions) {}

    public List<Category> categories() {
        access.actor();
        return db.query(
                "select code,name,parent_code from knowledge.doc_category order by name",
                (r, n) -> new Category(r.getString(1), r.getString(2), r.getString(3)));
    }

    public UUID category(Category input) {
        var actor = access.require("config:edit");
        check(
                input.code().matches("[A-Z][A-Z0-9_]{0,39}")
                        && !input.code().equals(input.parentCode()));
        UUID id =
                db.queryForObject(
                        "insert into knowledge.doc_category(code,name,parent_code,created_by) values(?,?,?,?) returning id",
                        UUID.class,
                        input.code(),
                        input.name(),
                        input.parentCode(),
                        actor);
        access.log("category.created", id);
        return id;
    }

    public Edition create(Draft form) {
        var user = access.require("doc:edit");
        access.validate(form.audience());
        check(form.number().equals(form.number().strip()));
        if (!access.equipment(form.equipmentId())) throw absent();
        if (form.classId() != null) classes.get(form.classId());
        if (form.equipmentId() != null && form.classId() != null)
            check(form.classId().equals(equipment.get(form.equipmentId()).classId()));
        if (form.regulationId() != null) currentRegulation(form.regulationId());
        check(categories().stream().anyMatch(row -> row.code().equals(form.category())));
        if (form.fileId() == null) check(form.posterId() == null);
        int rev = 1;
        if (form.previousId() != null) {
            if (db.queryForList(
                            "select id from knowledge.document_version where id=? for update",
                            UUID.class,
                            form.previousId())
                    .isEmpty()) throw absent();
            var old = detail(form.previousId());
            if (!old.number().equals(form.number())
                    || !old.category().equals(form.category())
                    || !old.availableActions().contains("revise")) throw conflict();
            rev = old.revision() + 1;
        }
        var id =
                db
                        .query(
                                """
            insert into knowledge.document_version(number,revision,category,title,body,change_note,effective,review_days,
            audience,file_id,regulation_id,equipment_id,class_id,owner_org_id,created_by)
            values(?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?,?,?) on conflict do nothing returning id
            """,
                                (r, n) -> r.getObject(1, UUID.class),
                                form.number(),
                                rev,
                                form.category(),
                                form.title(),
                                form.body(),
                                form.changeNote(),
                                form.effective(),
                                form.reviewDays(),
                                json.writeValueAsString(form.audience()),
                                form.fileId(),
                                form.regulationId(),
                                form.equipmentId(),
                                form.classId(),
                                access.owner(),
                                user)
                        .stream()
                        .findFirst()
                        .orElseThrow(LibraryAccess::conflict);
        if (form.fileId() != null) {
            files.attachPrivate(form.fileId(), "KB_DOC", id, "KB_SOURCE");
            var source = files.content(form.fileId(), false);
            String mime = source.mimeType();
            boolean video = "video/mp4".equals(mime);
            check(video == (form.posterId() != null));
            if (video) {
                check(Set.of("SYS_HELP", "COURSE").contains(form.category()));
                HelpVideo.requirePlayable(source.content());
                files.attachPrivate(form.posterId(), "KB_DOC", id, "KB_SOURCE");
                check("image/jpeg".equals(files.content(form.posterId(), false).mimeType()));
            } else check(isDocument(mime));
            String full = video ? "" : text.extract(form.fileId());
            db.update(
                    "update knowledge.document_version set mime=?,extracted=?,poster_id=? where id=?",
                    mime,
                    full,
                    form.posterId(),
                    id);
        }
        access.log("doc.created", id);
        return detail(id);
    }

    private static boolean isDocument(String mime) {
        return Set.of(
                        "application/pdf",
                        "application/msword",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                .contains(mime);
    }

    public String media(UUID id) {
        var row = detail(id);
        if (row.fileId() == null) throw absent();
        var payload = files.content(row.fileId(), false);
        if (!access.canAccess(access.actor(), id)) throw absent();
        return Base64.getEncoder().encodeToString(payload.content());
    }

    public Edition detail(UUID id) {
        if (!access.canAccess(access.actor(), id)) throw absent();
        return db.query(
                        "select * from knowledge.document_version where id=?",
                        (r, n) -> {
                            List<String> actions = new ArrayList<>();
                            String status = r.getString("status");
                            if (access.has("doc:edit")
                                    && access.owner()
                                            .equals(r.getObject("owner_org_id", UUID.class))) {
                                if ("DRAFT".equals(status)
                                        && access.actor()
                                                .equals(r.getObject("created_by", UUID.class)))
                                    actions.add("submit");
                                if ("PUBLISHED".equals(status)) {
                                    if (db.queryForList(
                                                    """
                        select id from knowledge.document_version where number=? and status in ('DRAFT','PENDING_APPROVAL','SCHEDULED')
                        """,
                                                    UUID.class,
                                                    r.getString("number"))
                                            .isEmpty())
                                        actions.addAll(List.of("revise", "abolish"));
                                    if (r.getObject("review_days") != null)
                                        actions.add("review-confirm");
                                }
                            }
                            if ("PUBLISHED".equals(status) && access.has("read:manage"))
                                actions.add("campaign");
                            if ("PUBLISHED".equals(status)
                                    && "SYS_HELP".equals(r.getString("category"))
                                    && access.has("help:edit")) actions.add("bind");
                            return new Edition(
                                    id,
                                    r.getString("number"),
                                    r.getInt("revision"),
                                    r.getString("category"),
                                    r.getString("title"),
                                    r.getString("body"),
                                    r.getString("change_note"),
                                    r.getObject("effective", LocalDate.class),
                                    r.getObject("review_due", LocalDate.class),
                                    access.audience(r.getString("audience")),
                                    r.getObject("file_id", UUID.class),
                                    r.getString("mime"),
                                    r.getObject("regulation_id", UUID.class),
                                    r.getObject("equipment_id", UUID.class),
                                    r.getObject("class_id", UUID.class),
                                    status,
                                    r.getInt("version"),
                                    r.getObject("poster_id", UUID.class),
                                    actions);
                        },
                        id)
                .getFirst();
    }

    public List<Edition> documents(String number, UUID equipmentId) {
        var user = access.actor();
        if (!access.equipment(equipmentId)) throw absent();
        var classId = equipmentId == null ? null : equipment.get(equipmentId).classId();
        return db
                .queryForList(
                        """
            select id from knowledge.document_version where (?::text is null or number=?)
              and (?::uuid is null or equipment_id=? or (equipment_id is null and class_id=?))
            order by number,revision desc
            """,
                        UUID.class,
                        number,
                        number,
                        equipmentId,
                        equipmentId,
                        classId)
                .stream()
                .filter(
                        id ->
                                access.readable(user, id, number != null)
                                        || equipmentId == null && access.drafts(user, id))
                .map(this::detail)
                .toList();
    }

    public DocumentRef original(UUID id) {
        if (!access.readable(access.actor(), id, true)) throw absent();
        var d = detail(id);
        return new DocumentRef(id, d.number(), d.revision(), d.title());
    }

    public List<DocumentRef> forEquipment(UUID id, UUID classId) {
        if (id == null
                || !access.equipment(id)
                || !Objects.equals(classId, equipment.get(id).classId())) throw absent();
        return documents(null, id).stream().map(r -> original(r.id())).toList();
    }

    public List<Course> notices() {
        return documents(null, null).stream()
                .filter(d -> "POLICY".equals(d.category()) && "PUBLISHED".equals(d.status()))
                .map(d -> notice(d.id()))
                .toList();
    }

    public Course notice(UUID id) {
        if (!access.readable(access.actor(), id, false)) throw absent();
        var d = detail(id);
        if (!"POLICY".equals(d.category())) throw absent();
        return new Course(id, d.title(), d.body(), d.fileId(), d.mime());
    }

    public Course course(UUID id) {
        if (!access.readable(access.actor(), id, false)) throw absent();
        var d = detail(id);
        if (!"COURSE".equals(d.category())) throw absent();
        return new Course(id, d.title(), d.body(), d.fileId(), d.mime());
    }

    public Edition transition(UUID id, String action, Change request) {
        var actor = access.require("doc:edit");
        var lock =
                db.queryForList(
                        "select version from knowledge.document_version where id=? for update",
                        Integer.class,
                        id);
        if (lock.isEmpty()) throw absent();
        var doc = detail(id);
        if (!doc.availableActions().contains(action) || doc.version() != request.version())
            throw conflict();
        if ("review-confirm".equals(action)) {
            db.update(
                    """
                update knowledge.document_version set review_due=?::date+review_days,updated_at=?,updated_by=?,version=version+1 where id=?
                """,
                    access.today(),
                    access.now(),
                    actor,
                    id);
        } else {
            String operation =
                    switch (action) {
                        case "submit" -> "PUBLISH";
                        case "abolish" -> "ABOLISH";
                        default -> throw bad();
                    };
            if ("PUBLISH".equals(operation) && doc.regulationId() != null)
                currentRegulation(doc.regulationId());
            String rule = "KB_PUBLISH_FLOW";
            var version = rules.pin(List.of(rule)).get(rule);
            Map<String, Object> facts = new HashMap<>();
            facts.put("action", operation);
            facts.put("doc.categoryCode", doc.category());
            facts.put("doc.ownerOrgId", access.owner());
            var flow =
                    rules.evaluateAndLog(rule, version, new Facts(facts), "KB_DOC", id)
                            .outputs()
                            .get("flowCode");
            if (!(flow instanceof String code) || code.isBlank()) throw conflict();
            facts.put("ownerOrgId", access.owner());
            var instance =
                    approval.start(
                            new StartApproval(
                                    "KB_DOC",
                                    id,
                                    doc.number(),
                                    "受控资料审批",
                                    "APPROVAL",
                                    code,
                                    facts,
                                    actor));
            db.update(
                    "insert into knowledge.review(document_id,action,instance_id,submitted_version,rule_id,created_by) values(?,?,?,?,?,?)",
                    id,
                    operation,
                    instance,
                    doc.version() + 1,
                    version,
                    actor);
            db.update(
                    "update knowledge.document_version set status=?,updated_at=?,updated_by=?,version=version+1 where id=?",
                    "PUBLISH".equals(operation) ? "PENDING_APPROVAL" : "ABOLISH_PENDING",
                    access.now(),
                    actor,
                    id);
        }
        access.log("doc." + action, id);
        return detail(id);
    }

    public List<Regulation> regulations() {
        access.actor();
        var edit = access.has("regulation:edit");
        return db.query(
                "select * from knowledge.regulation order by number",
                (r, n) ->
                        new Regulation(
                                r.getObject("id", UUID.class),
                                r.getString("number"),
                                r.getString("title"),
                                r.getString("issuer"),
                                r.getString("kind"),
                                r.getObject("effective", LocalDate.class),
                                r.getString("specialty"),
                                r.getObject("file_id", UUID.class),
                                r.getString("status"),
                                r.getObject("replacement", UUID.class),
                                r.getInt("version"),
                                edit && "CURRENT".equals(r.getString("status"))
                                        ? List.of("supersede", "abolish")
                                        : List.of()));
    }

    public UUID regulation(Statute form) {
        var user = access.require("regulation:edit");
        check(form.effective() != null);
        var id =
                db.queryForObject(
                        """
            insert into knowledge.regulation(number,title,issuer,kind,effective,specialty,file_id,created_by)
            values(?,?,?,?,?,?,?,?) returning id
            """,
                        UUID.class,
                        form.number(),
                        form.title(),
                        form.issuer(),
                        form.kind(),
                        form.effective(),
                        form.specialty(),
                        form.fileId(),
                        user);
        if (form.fileId() != null) {
            files.attachPrivate(form.fileId(), "KB_REGULATION", id, "KB_SOURCE");
            check(isDocument(files.content(form.fileId(), false).mimeType()));
        }
        access.log("regulation.created", id);
        return id;
    }

    void currentRegulation(UUID id) {
        if (db.queryForList(
                        "select id from knowledge.regulation where id=? and status='CURRENT' for share",
                        UUID.class,
                        id)
                .isEmpty()) throw absent();
    }

    public UUID replace(UUID id, String action, Change change) {
        var actor = access.require("regulation:edit");
        if ("supersede".equals(action)) {
            check(change.replacement() != null && !id.equals(change.replacement()));
            currentRegulation(change.replacement());
        } else check("abolish".equals(action) && change.replacement() == null);
        if (db.update(
                        "update knowledge.regulation set status=?,replacement=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=? and status='CURRENT'",
                        change.replacement() == null ? "ABOLISHED" : "SUPERSEDED",
                        change.replacement(),
                        access.now(),
                        actor,
                        id,
                        change.version())
                != 1) throw conflict();
        db.queryForList(
                        "select distinct created_by from knowledge.document_version where regulation_id=?",
                        UUID.class,
                        id)
                .forEach(
                        user -> access.message(user, "regulation.superseded", "引用标准已变更，请复核", null));
        access.log("regulation." + action, id);
        return id;
    }

    public UUID bind(Binding form) {
        var user = access.require("help:edit");
        if (!access.readable(user, form.documentId(), false)
                || !"SYS_HELP".equals(detail(form.documentId()).category())) throw absent();
        if (Boolean.TRUE.equals(form.disabled())) {
            var key =
                    db
                            .query(
                                    """
                update knowledge.help_topic set enabled=false,updated_at=?,updated_by=?,version=version+1
                where page=? and document_id=? and role_id is not distinct from ? returning id
                """,
                                    (r, n) -> r.getObject(1, UUID.class),
                                    access.now(),
                                    user,
                                    form.page(),
                                    form.documentId(),
                                    form.roleId())
                            .stream()
                            .findFirst()
                            .orElseThrow(LibraryAccess::absent);
            access.log("help.unbound", key);
            return key;
        }
        var id =
                db.queryForObject(
                        """
            insert into knowledge.help_topic(page,document_id,role_id,created_by) values(?,?,?,?)
            on conflict(page,document_id,role_id) do update set enabled=true,version=knowledge.help_topic.version+1 returning id
            """,
                        UUID.class,
                        form.page(),
                        form.documentId(),
                        form.roleId(),
                        user);
        access.log("help.bound", id);
        return id;
    }

    public List<Edition> help(String page) {
        var actor = access.actor();
        return db
                .query(
                        "select document_id,role_id from knowledge.help_topic where enabled and page=?",
                        (r, n) -> {
                            var role = r.getObject(2, UUID.class);
                            return role == null || access.role(actor, role)
                                    ? r.getObject(1, UUID.class)
                                    : null;
                        },
                        page)
                .stream()
                .filter(Objects::nonNull)
                .distinct()
                .filter(id -> access.readable(actor, id, false))
                .map(this::detail)
                .toList();
    }

    public List<Edition> unread() {
        var info = build.getIfAvailable();
        if (info == null) return List.of();
        UUID actor = access.actor();
        return help("release." + info.getVersion()).stream()
                .filter(
                        d ->
                                db.queryForList(
                                                "select id from knowledge.release_note_read where user_id=? and document_id=?",
                                                UUID.class,
                                                actor,
                                                d.id())
                                        .isEmpty())
                .toList();
    }

    public UUID markRead(UUID id) {
        if (unread().stream().noneMatch(d -> id.equals(d.id()))) throw absent();
        db.update(
                "insert into knowledge.release_note_read(user_id,document_id) values(?,?) on conflict do nothing",
                access.actor(),
                id);
        return id;
    }
}
