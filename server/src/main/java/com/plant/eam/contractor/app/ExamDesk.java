package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.FileContentApi;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.*;
import com.plant.eam.knowledge.api.QuestionBankApi.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "考试仅当前在用终端、监考人、人员及原卷同一组合可取，补考和提交在人员锁内办理")
public class ExamDesk {
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<EntryDesk> entries;

    private final JdbcTemplate db;
    private final ContractorAccess gate;
    private final CoursewareApi courses;
    private final QuestionBankApi bank;
    private final QualificationLedger ledger;
    private final ObjectMapper json;
    private final FileContentApi binary;
    private final RegistrationDesk registration;
    private final DictionaryApi dict;

    public ExamDesk(
            JdbcTemplate db,
            ContractorAccess gate,
            CoursewareApi courses,
            QuestionBankApi bank,
            QualificationLedger ledger,
            ObjectMapper json,
            FileContentApi binary,
            RegistrationDesk registration,
            DictionaryApi dict) {
        this.db = db;
        this.gate = gate;
        this.courses = courses;
        this.bank = bank;
        this.ledger = ledger;
        this.json = json;
        this.binary = binary;
        this.registration = registration;
        this.dict = dict;
    }

    public record SchemeInput(
            @NotBlank String code,
            @NotBlank String name,
            @NotNull UUID courseId,
            @NotBlank String entryType,
            @NotBlank String level,
            @NotNull List<DrawRule> rules,
            @Min(0) @Max(100) int passScore,
            @Min(0) int maxRetries,
            @Positive int validMonths) {}

    public record Scheme(
            UUID id,
            String code,
            String name,
            UUID courseId,
            String entryType,
            String level,
            List<DrawRule> rules,
            int passScore,
            int maxRetries,
            int validMonths) {}

    public record StartExam(
            @NotNull UUID requestId,
            @NotNull UUID personId,
            @NotNull UUID schemeId,
            @NotBlank String identity,
            @NotBlank String photo,
            boolean confirmed) {
        public String toString() {
            return "现场核身";
        }
    }

    public record Sitting(UUID id, UUID personId, UUID schemeId, int attemptNo, Paper paper) {}

    public record Selection(@NotNull UUID questionId, @NotNull List<String> choices) {}

    public record Submission(@NotNull List<@Valid Selection> answers, boolean acknowledged) {}

    public record ExamResult(
            UUID id,
            UUID personId,
            UUID schemeId,
            int attemptNo,
            OffsetDateTime finishedAt,
            Integer score,
            Boolean passed,
            LocalDate validTo) {}

    public UUID create(SchemeInput input) {
        UUID actor = gate.require("exam:edit");
        courses.course(input.courseId());
        valid(
                switch (input.entryType()) {
                    case "CONSTRUCTION" ->
                            Set.of("FACTORY", "WORKSHOP", "TEAM").contains(input.level())
                                    && !input.rules().isEmpty();
                    case "SERVICE" -> "NOTICE".equals(input.level()) && !input.rules().isEmpty();
                    case "INSPECTION" -> "NOTICE".equals(input.level()) && input.rules().isEmpty();
                    default -> false;
                });
        var categories = new HashSet<String>();
        for (var rule : input.rules()) {
            valid(rule != null && rule.count() > 0 && categories.add(rule.category()));
            dict.requireEnabledForReference("QUESTION_CATEGORY", rule.category());
        }
        var id =
                db.queryForObject(
                        """
            insert into contractor.exam_scheme(code,name,course_id,entry_type,level,rules,pass_score,max_retries,valid_months,created_by)
            values(?,?,?,?,?,?::jsonb,?,?,?,?) returning id
            """,
                        UUID.class,
                        input.code(),
                        input.name(),
                        input.courseId(),
                        input.entryType(),
                        input.level(),
                        json.writeValueAsString(input.rules()),
                        input.passScore(),
                        input.maxRetries(),
                        input.validMonths(),
                        actor);
        gate.log("exam.scheme", id);
        return id;
    }

    public List<Scheme> schemes() {
        if (!gate.has("exam:proctor")) gate.require("exam:view");
        return db.query(
                "select * from contractor.exam_scheme where enabled order by code",
                (r, n) ->
                        new Scheme(
                                r.getObject("id", UUID.class),
                                r.getString("code"),
                                r.getString("name"),
                                r.getObject("course_id", UUID.class),
                                r.getString("entry_type"),
                                r.getString("level"),
                                List.of(json.readValue(r.getString("rules"), DrawRule[].class)),
                                r.getInt("pass_score"),
                                r.getInt("max_retries"),
                                r.getInt("valid_months")));
    }

    private Scheme scheme(UUID id) {
        return schemes().stream()
                .filter(s -> s.id().equals(id))
                .findFirst()
                .orElseThrow(ContractorAccess::absent);
    }

    public CoursewareApi.Course course(UUID id) {
        gate.require("exam:proctor");
        gate.device();
        return courses.course(scheme(id).courseId());
    }

    public List<ExamResult> records(UUID personId) {
        gate.require("exam:view");
        gate.person(personId, false);
        return db.query(
                "select * from contractor.training_record where person_id=? order by created_at desc",
                (r, n) -> result(r),
                personId);
    }

    private ExamResult result(java.sql.ResultSet r) throws java.sql.SQLException {
        return new ExamResult(
                r.getObject("id", UUID.class),
                r.getObject("person_id", UUID.class),
                r.getObject("scheme_id", UUID.class),
                r.getInt("attempt_no"),
                r.getObject("finished_at", OffsetDateTime.class),
                (Integer) r.getObject("score"),
                (Boolean) r.getObject("passed"),
                r.getObject("valid_to", LocalDate.class));
    }

    public Sitting start(StartExam input) {
        var actor = gate.require("exam:proctor");
        var device = gate.device();
        var company = gate.person(input.personId(), true);
        var evidence = ledger.check(company, input.personId());
        if (!ledger.canTrain(company, input.personId()) || !input.confirmed()) throw conflict();
        var scheme = scheme(input.schemeId());
        courses.course(scheme.courseId());
        registration.verify(input.personId(), new RegistrationDesk.IdentityCheck(input.identity()));
        var photo = RegistrationDesk.image(input.photo(), false);
        var existing =
                db.queryForList(
                        """
            select * from contractor.training_record where person_id=? and scheme_id=? and generation=?
            and (request_id=? or finished_at is null) order by created_at desc
            """,
                        input.personId(),
                        input.schemeId(),
                        evidence.generation(),
                        input.requestId());
        if (!existing.isEmpty()) {
            var row = existing.getFirst();
            if (!actor.equals(row.get("created_by"))
                    || !device.equals(row.get("device_id"))
                    || row.get("finished_at") != null
                    || !input.requestId().equals(row.get("request_id"))
                    || !Arrays.equals(photo, binary.decrypt((byte[]) row.get("photo"))))
                throw conflict();
            return sitting(row);
        }
        if (evidence.passedLevels().contains(scheme.entryType() + ":" + scheme.level()))
            throw conflict();
        var count =
                db.queryForMap(
                        """
            select count(*) as total,count(*) filter(where not passed and attempt_no>coalesce(
                (select max(attempt_no) from contractor.training_record where person_id=? and scheme_id=? and generation=? and passed),0)) as failed
            from contractor.training_record where person_id=? and scheme_id=? and generation=?
            """,
                        input.personId(),
                        input.schemeId(),
                        evidence.generation(),
                        input.personId(),
                        input.schemeId(),
                        evidence.generation());
        int attempt = ((Number) count.get("total")).intValue() + 1;
        if (((Number) count.get("failed")).intValue() > scheme.maxRetries()) throw conflict();
        var paper = scheme.rules().isEmpty() ? null : bank.draw(scheme.rules());
        var id =
                db.queryForObject(
                        """
            insert into contractor.training_record(company_id,person_id,scheme_id,generation,attempt_no,device_id,photo,paper_id,
                request_id,created_by,created_at) values(?,?,?,?,?,?,?,?,?,?,?) returning id
            """,
                        UUID.class,
                        company,
                        input.personId(),
                        input.schemeId(),
                        evidence.generation(),
                        attempt,
                        device,
                        binary.encrypt(photo),
                        paper == null ? null : paper.id(),
                        input.requestId(),
                        actor,
                        gate.now());
        gate.log("exam.started", id);
        return new Sitting(id, input.personId(), input.schemeId(), attempt, paper);
    }

    private Sitting sitting(Map<String, Object> row) {
        UUID paper = (UUID) row.get("paper_id");
        return new Sitting(
                (UUID) row.get("id"),
                (UUID) row.get("person_id"),
                (UUID) row.get("scheme_id"),
                (int) row.get("attempt_no"),
                paper == null ? null : bank.paper(paper));
    }

    public List<Sitting> pending() {
        var actor = gate.require("exam:proctor");
        var device = gate.device();
        gate.require("person:view");
        gate.require("company:view");
        return db
                .queryForList(
                        """
            select t.* from contractor.training_record t join contractor.ext_person p on p.id=t.person_id
            where t.created_by=? and t.device_id=? and t.finished_at is null and t.generation=p.generation
            """,
                        actor,
                        device)
                .stream()
                .filter(
                        row ->
                                gate.allowed((UUID) row.get("company_id"), true)
                                        && gate.allowed((UUID) row.get("company_id"), false)
                                        && ledger.canTrain(
                                                (UUID) row.get("company_id"),
                                                (UUID) row.get("person_id")))
                .map(this::sitting)
                .toList();
    }

    public ExamResult submit(UUID id, Submission input) {
        var actor = gate.require("exam:proctor");
        var device = gate.device();
        var person =
                db
                        .queryForList(
                                "select person_id from contractor.training_record where id=? and device_id=? and created_by=?",
                                UUID.class,
                                id,
                                device,
                                actor)
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        var company = gate.person(person, true);
        var evidence = ledger.check(company, person);
        var row =
                db
                        .queryForList(
                                "select * from contractor.training_record where id=? and company_id=? and generation=? for update",
                                id,
                                company,
                                evidence.generation())
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        if (!ledger.canTrain(company, person)) throw conflict();
        var scheme = scheme((UUID) row.get("scheme_id"));
        Map<UUID, List<String>> choices = new TreeMap<>();
        for (var item : input.answers())
            valid(item != null && choices.putIfAbsent(item.questionId(), item.choices()) == null);
        UUID paper = (UUID) row.get("paper_id");
        valid(paper == null ? input.acknowledged() && choices.isEmpty() : !input.acknowledged());
        String answers = json.writeValueAsString(choices);
        if (row.get("finished_at") != null) {
            if (!json.readTree(row.get("answers").toString()).equals(json.readTree(answers)))
                throw conflict();
        } else {
            int score = paper == null ? 100 : bank.score(paper, choices);
            boolean pass = score >= scheme.passScore();
            db.update(
                    """
                update contractor.training_record set finished_at=?,answers=?::jsonb,score=?,passed=?,valid_to=?,updated_at=?,
                    updated_by=?,version=version+1 where id=?
                """,
                    gate.now(),
                    answers,
                    score,
                    pass,
                    pass ? gate.day().plusMonths(scheme.validMonths()).minusDays(1) : null,
                    gate.now(),
                    actor,
                    id);
            // Q-702：仅记录本轮本类成绩。解除人员暂停的依据未定，交卷不得变更准入状态。
            gate.log("exam.submitted", id);
            if (pass && entries != null) entries.getObject().trainingUpdated(company, person);
        }
        return db.query(
                        "select * from contractor.training_record where id=?",
                        (r, n) -> result(r),
                        id)
                .getFirst();
    }
}
