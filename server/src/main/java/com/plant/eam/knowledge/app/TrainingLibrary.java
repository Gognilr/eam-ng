package com.plant.eam.knowledge.app;

import static com.plant.eam.knowledge.app.LibraryAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "题库维护单独授权，原卷仅供考试服务内部调用。培训记录按人员和课件双重可见性筛选")
public class TrainingLibrary implements QuestionBankApi {
    private static final int MIN_CHOICES = 2;
    private static final int BOOLEAN_CHOICES = 2;
    private static final int MIN_MULTIPLE_ANSWERS = 2;

    private final JdbcTemplate db;
    private final LibraryAccess access;
    private final ObjectMapper json;
    private final DictionaryApi dict;
    private final CoursewareApi courses;
    private final OrgPersonReferenceApi people;

    public TrainingLibrary(
            JdbcTemplate db,
            LibraryAccess access,
            ObjectMapper json,
            DictionaryApi dict,
            CoursewareApi courses,
            OrgPersonReferenceApi people) {
        this.db = db;
        this.access = access;
        this.json = json;
        this.dict = dict;
        this.courses = courses;
        this.people = people;
    }

    public record QuestionInput(
            @NotBlank String category,
            @NotBlank String kind,
            @NotBlank String stem,
            @NotEmpty List<@NotBlank String> choices,
            @NotEmpty List<String> answer,
            @NotBlank String explanation) {}

    public record QuestionBatch(@NotEmpty List<@NotNull @Valid QuestionInput> items) {}

    public record Training(
            @NotNull UUID courseId,
            @NotNull UUID personId,
            @NotNull OffsetDateTime heldAt,
            @Min(0) @Max(100) Integer score) {}

    private List<String> strings(String data) {
        return List.of(json.readValue(data, String[].class));
    }

    public List<Item> questions(String category) {
        access.require("question:edit");
        return items(category);
    }

    private List<Item> items(String category) {
        return db.query(
                """
            select id,kind,stem,choices from knowledge.question where enabled and category=? order by id
            """,
                (r, n) ->
                        new Item(
                                r.getObject(1, UUID.class),
                                r.getString(2),
                                r.getString(3),
                                strings(r.getString(4))),
                category);
    }

    public UUID add(QuestionInput q) {
        var actor = access.require("question:edit");
        dict.requireEnabledForReference("QUESTION_CATEGORY", q.category());
        check(
                Set.of("SINGLE", "MULTIPLE", "BOOLEAN").contains(q.kind())
                        && q.choices().size() >= MIN_CHOICES
                        && q.choices().stream().distinct().count() == q.choices().size()
                        && (!"BOOLEAN".equals(q.kind()) || q.choices().size() == BOOLEAN_CHOICES)
                        && ("MULTIPLE".equals(q.kind())
                                ? q.answer().size() >= MIN_MULTIPLE_ANSWERS
                                : q.answer().size() == 1));
        validate(q.choices(), q.answer());
        var id =
                db.queryForObject(
                        """
            insert into knowledge.question(category,kind,stem,choices,answer,explanation,created_by)
            values(?,?,?,?::jsonb,?::jsonb,?,?) returning id
            """,
                        UUID.class,
                        q.category(),
                        q.kind(),
                        q.stem(),
                        json.writeValueAsString(q.choices()),
                        json.writeValueAsString(q.answer()),
                        q.explanation(),
                        actor);
        access.log("question.created", id);
        return id;
    }

    public List<UUID> importQuestions(QuestionBatch batch) {
        access.require("question:edit");
        return batch.items().stream().map(this::add).toList();
    }

    public UUID replace(UUID id, QuestionInput input) {
        disable(id);
        return add(input);
    }

    public UUID disable(UUID id) {
        var actor = access.require("question:edit");
        if (db.update(
                        """
            update knowledge.question set enabled=false,updated_at=?,updated_by=?,version=version+1
            where id=? and enabled
            """,
                        access.now(),
                        actor,
                        id)
                != 1) throw conflict();
        access.log("question.disabled", id);
        return id;
    }

    private void validate(List<String> choices, List<String> answer) {
        check(answer != null && answer.stream().distinct().count() == answer.size());
        for (String value : answer)
            check(
                    value != null
                            && value.matches("0|[1-9][0-9]{0,6}")
                            && Integer.parseInt(value) < choices.size());
    }

    public Paper draw(List<DrawRule> rules) {
        check(rules != null && !rules.isEmpty());
        var result = new ArrayList<Item>();
        var seen = new HashSet<String>();
        for (var rule : rules) {
            check(rule != null && rule.count() > 0 && seen.add(rule.category()));
            dict.requireEnabledForReference("QUESTION_CATEGORY", rule.category());
            var pool = new ArrayList<>(items(rule.category()));
            if (pool.size() < rule.count()) throw conflict();
            Collections.shuffle(pool);
            result.addAll(pool.subList(0, rule.count()));
        }
        UUID id =
                db.queryForObject(
                        "insert into knowledge.paper(questions) values(?::jsonb) returning id",
                        UUID.class,
                        json.writeValueAsString(result));
        return new Paper(id, List.copyOf(result));
    }

    public Paper paper(UUID id) {
        return db
                .query(
                        "select questions from knowledge.paper where id=?",
                        (r, n) ->
                                new Paper(
                                        id, List.of(json.readValue(r.getString(1), Item[].class))),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(LibraryAccess::absent);
    }

    public int score(UUID id, Map<UUID, List<String>> answers) {
        var list = paper(id).questions();
        check(answers != null && answers.size() == list.size());
        int correct = 0;
        for (var item : list) {
            var selected = answers.get(item.id());
            validate(item.choices(), selected);
            check("MULTIPLE".equals(item.kind()) || selected.size() <= 1);
            var answer =
                    strings(
                            db.queryForObject(
                                    "select answer::text from knowledge.question where id=?",
                                    String.class,
                                    item.id()));
            if (Set.copyOf(answer).equals(Set.copyOf(selected))) correct++;
        }
        return correct * 100 / list.size();
    }

    public UUID register(Training input) {
        var actor = access.require("training:edit");
        if (!access.person(input.personId())) throw absent();
        people.lockActiveVisible(input.personId());
        courses.course(input.courseId());
        check(!input.heldAt().isAfter(access.now()));
        var id =
                db.queryForObject(
                        """
            insert into knowledge.internal_training(course_id,person_id,held_at,score,created_by)
            values(?,?,?,?,?) returning id
            """,
                        UUID.class,
                        input.courseId(),
                        input.personId(),
                        input.heldAt(),
                        input.score(),
                        actor);
        access.log("training.created", id);
        return id;
    }

    public List<Training> history(UUID personId) {
        access.require("training:edit");
        if (!access.person(personId)) throw absent();
        return db
                .query(
                        "select * from knowledge.internal_training where person_id=? order by held_at desc",
                        (r, n) ->
                                new Training(
                                        r.getObject("course_id", UUID.class),
                                        personId,
                                        r.getObject("held_at", OffsetDateTime.class),
                                        (Integer) r.getObject("score")),
                        personId)
                .stream()
                .filter(v -> access.readable(access.actor(), v.courseId(), true))
                .toList();
    }
}
