package com.plant.eam.contractor.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.FileContentApi;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.knowledge.api.CoursewareApi;
import com.plant.eam.knowledge.api.QuestionBankApi;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

public abstract class RetrainingScenarioFixture extends AuthzScenarioSupport {
    @Autowired private QualificationLedger ledger;
    @Autowired private SensitiveFieldApi cipher;
    @Autowired private FileContentApi files;
    @Autowired private Clock clock;

    private final UUID company = UUID.randomUUID();
    private final UUID person = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();
    private final QuestionBankApi bank = mock(QuestionBankApi.class);
    private UUID actor;
    private ExamDesk desk;

    @BeforeEach
    protected void prepare() {
        var users = createDemoUsers();
        actor = users.authorUserId();
        authzJdbc.update(
                """
                insert into contractor.company(id,name,owner_org_id,specialty_code,valid_from,enabled,
                    created_at,updated_at,created_by,updated_by,admitted_until)
                values(?,'虚构复训单位',?,'S-A','2023-01-01',true,current_timestamp,current_timestamp,?,?,'2099-01-01')
                """,
                company,
                users.authorOrgId(),
                actor,
                actor);
        var consent =
                authzJdbc.queryForObject(
                        """
                insert into contractor.consent(company_id,notice_id,notice,ink,device_id,used_at,created_by)
                values(?,?,'虚构告知',?,?,current_timestamp,?) returning id
                """,
                        UUID.class,
                        company,
                        UUID.randomUUID(),
                        files.encrypt(new byte[] {1}),
                        device,
                        actor);
        var identity = cipher.protect("虚构证件" + person);
        authzJdbc.update(
                """
                insert into contractor.ext_person(id,company_id,name,identity_hash,identity_cipher,identity_mask,
                    consent_id,face,created_by) values(?,?,'虚构学员',?,?,?,?,?,?)
                """,
                person,
                company,
                identity.hash(),
                identity.encrypted(),
                identity.masked(),
                consent,
                files.encrypt(new byte[] {2}),
                actor);

        // 本场景从已核身的原卷开始。监考身份和判分结果用夹具，交卷、资格、分类型成绩使用实际服务和数据库。
        var proctor = mock(ContractorAccess.class);
        when(proctor.require("exam:proctor")).thenReturn(actor);
        when(proctor.has("exam:proctor")).thenReturn(true);
        when(proctor.device()).thenReturn(device);
        when(proctor.person(person, true)).thenReturn(company);
        when(proctor.now()).thenReturn(OffsetDateTime.now(clock));
        when(proctor.day()).thenReturn(LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai"))));
        desk =
                new ExamDesk(
                        authzJdbc,
                        proctor,
                        mock(CoursewareApi.class),
                        bank,
                        ledger,
                        objectMapper,
                        files,
                        mock(RegistrationDesk.class),
                        mock(DictionaryApi.class));
        assertThat(ledger.check(company, person).admitted()).isTrue();
    }

    protected final void verifyServicePassDoesNotRestoreEntry() {
        ledger.violation(company, person, UUID.randomUUID(), 6);
        var current = ledger.check(company, person);
        assertThat(current.generation()).isOne();
        assertThat(current.blocked()).isTrue();
        assertThat(ledger.canTrain(company, person)).isTrue();
        pass("SERVICE", "NOTICE");
        assertThat(ledger.check(company, person).passedLevels()).containsExactly("SERVICE:NOTICE");
        assertSuspended();
    }

    protected final void verifyIndependentSuspensionIsNotAnExamOutcome() {
        authzJdbc.update("update contractor.ext_person set suspended=true where id=?", person);
        assertThat(ledger.canTrain(company, person)).isTrue();
        for (String level : List.of("FACTORY", "WORKSHOP", "TEAM")) {
            pass("CONSTRUCTION", level);
            assertSuspended();
        }
        assertThat(ledger.check(company, person).passedLevels())
                .containsExactlyInAnyOrder(
                        "CONSTRUCTION:FACTORY", "CONSTRUCTION:WORKSHOP", "CONSTRUCTION:TEAM");
        pass("SERVICE", "NOTICE");
        assertThat(ledger.check(company, person).passedLevels())
                .containsExactlyInAnyOrder(
                        "CONSTRUCTION:FACTORY",
                        "CONSTRUCTION:WORKSHOP",
                        "CONSTRUCTION:TEAM",
                        "SERVICE:NOTICE");
        assertSuspended();
    }

    protected final void verifyBlacklistStillBlocksSubmission() {
        authzJdbc.update("update contractor.ext_person set suspended=true where id=?", person);
        assertThat(ledger.canTrain(company, person)).isTrue();
        var sitting = original("SERVICE", "NOTICE", UUID.randomUUID());
        authzJdbc.update(
                """
                insert into contractor.blacklist(company_id,person_id,source,reason)
                values(?,?,'MANUAL','虚构限制')
                """,
                company,
                person);
        assertThat(ledger.canTrain(company, person)).isFalse();
        assertThatThrownBy(() -> desk.submit(sitting, new ExamDesk.Submission(List.of(), false)))
                .isInstanceOf(BizException.class);
        assertThat(
                        authzJdbc.queryForObject(
                                "select finished_at is null from contractor.training_record where id=?",
                                Boolean.class,
                                sitting))
                .isTrue();
        assertSuspended();
    }

    private UUID original(String type, String level, UUID paper) {
        var scheme =
                authzJdbc.queryForObject(
                        """
                insert into contractor.exam_scheme(code,name,course_id,entry_type,level,rules,pass_score,max_retries,valid_months)
                values(?,'虚构复训方案',?,?,?,jsonb_build_array(jsonb_build_object('category','SAFETY_GENERAL','count',1)),80,1,12)
                returning id
                """,
                        UUID.class,
                        UUID.randomUUID().toString(),
                        UUID.randomUUID(),
                        type,
                        level);
        return authzJdbc.queryForObject(
                """
                insert into contractor.training_record(company_id,person_id,generation,scheme_id,attempt_no,
                    device_id,paper_id,request_id,created_by) values(?,?,?,?,1,?,?,?,?) returning id
                """,
                UUID.class,
                company,
                person,
                ledger.check(company, person).generation(),
                scheme,
                device,
                paper,
                UUID.randomUUID(),
                actor);
    }

    private void pass(String type, String level) {
        var question = UUID.randomUUID();
        var paper = UUID.randomUUID();
        var sitting = original(type, level, paper);
        var answer = List.of("0");
        when(bank.score(paper, Map.of(question, answer))).thenReturn(100);
        var input =
                new ExamDesk.Submission(List.of(new ExamDesk.Selection(question, answer)), false);
        var first = desk.submit(sitting, input);
        assertThat(first.passed()).isTrue();
        assertThat(first.score()).isEqualTo(100);
        assertThat(first.validTo()).isNotNull();
        assertThat(desk.submit(sitting, input)).isEqualTo(first);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from contractor.training_record where id=?",
                                Integer.class,
                                sitting))
                .isOne();
    }

    private void assertSuspended() {
        var evidence = ledger.check(company, person);
        assertThat(evidence.blocked()).isTrue();
        assertThat(evidence.admitted()).isFalse();
        assertThat(
                        authzJdbc.queryForObject(
                                "select suspended from contractor.ext_person where id=?",
                                Boolean.class,
                                person))
                .isTrue();
    }
}
