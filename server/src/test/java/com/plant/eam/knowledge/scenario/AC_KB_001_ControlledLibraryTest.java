package com.plant.eam.knowledge.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.module.RuleFactType;
import com.plant.eam.knowledge.api.QuestionBankApi;
import com.plant.eam.rule.api.RuleFactCatalogApi;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;

@DemoIntegrationTest
class AC_KB_001_ControlledLibraryTest extends AuthzScenarioSupport {
    @Autowired QuestionBankApi bank;
    @Autowired RuleFactCatalogApi facts;

    @Test
    @DisplayName("AC-KB-001 图纸审核的专业匹配使用单据已登记的设备专业事实")
    void drawingSpecialtyFact() {
        assertThat(facts.factsForDocType("DRAWING"))
                .filteredOn(fact -> "equipment.specialtyCode".equals(fact.key()))
                .singleElement()
                .satisfies(fact -> assertThat(fact.type()).isEqualTo(RuleFactType.STRING));
    }

    private MockHttpSession session;
    private UUID actor;
    private static final String ROOT = "/api/v1/knowledge/";

    @BeforeEach
    void prepare() throws Exception {
        var users = createDemoUsers();
        actor = users.authorUserId();
        for (String code :
                List.of("doc:edit", "read:manage", "question:edit", "regulation:edit", "help:edit"))
            grantUserPermission(actor, "knowledge:" + code);
        session = login(users.authorUsername(), users.authorPassword());
    }

    private ResultActions send(String route, Object input) throws Exception {
        return mockMvc.perform(
                post(ROOT + route)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(input)));
    }

    private UUID document(String category) throws Exception {
        var result =
                send(
                                "documents",
                                Map.of(
                                        "number",
                                        UUID.randomUUID().toString(),
                                        "category",
                                        category,
                                        "title",
                                        "虚构的启动规程",
                                        "body",
                                        "阅读原件",
                                        "effective",
                                        "2024-01-01",
                                        "changeNote",
                                        "初稿",
                                        "audience",
                                        Map.of("everyone", true)))
                        .andExpect(status().isOk())
                        .andReturn();
        return UUID.fromString(
                objectMapper
                        .readTree(result.getResponse().getContentAsByteArray())
                        .path("id")
                        .asText());
    }

    @Test
    @DisplayName("AC-KB-001 失去原岗位后不能沿用投递记录，原件、帮助和搜索共用可见性")
    void outside() throws Exception {
        var id = document("SYS_HELP");
        authzJdbc.update(
                "update knowledge.document_version set status='PUBLISHED', audience=jsonb_build_object('everyone',false,'postId',?::text) where id=?",
                UUID.randomUUID(),
                id);
        mockMvc.perform(get(ROOT + "documents/" + id).session(session))
                .andExpect(status().isNotFound());
        var list =
                mockMvc.perform(get(ROOT + "documents").session(session))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(list.getResponse().getContentAsString()).doesNotContain(id.toString());
    }

    @Test
    @DisplayName("AC-KB-002 先读原件再确认，重复投递只计一次")
    void receipt() throws Exception {
        var id = document("SYS_HELP");
        authzJdbc.update("update knowledge.document_version set status='PUBLISHED' where id=?", id);
        var key = UUID.randomUUID();
        authzJdbc.update(
                "insert into knowledge.campaign(id,source_type,source_id,due,mandatory,audience,created_by) values(?,'KB_DOC',?,'2099-01-01',true,'{\"everyone\":true}',?)",
                key,
                id,
                actor);
        authzJdbc.update(
                "insert into knowledge.reader(campaign_id,user_id) values(?,?)", key, actor);
        String prefix = "read-campaigns/" + key + "/actions/";
        send(prefix + "confirm", Map.of()).andExpect(status().isConflict());
        send(prefix + "open", Map.of()).andExpect(status().isOk());
        for (int i = 0; i < 2; i++) send(prefix + "confirm", Map.of()).andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from knowledge.reader where campaign_id=? and confirmed_at is not null",
                                Integer.class,
                                key))
                .isOne();
    }

    @Test
    @DisplayName("AC-KB-003 无效替代编号不能改变法规原件")
    void rollback() throws Exception {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into knowledge.regulation(id,number,title,issuer,kind,effective,created_by) values(?,?,'试行规范','虚构机构','标准','2025-01-01',?)",
                id,
                id.toString(),
                actor);
        send(
                        "regulations/" + id + "/actions/supersede",
                        Map.of("replacement", UUID.randomUUID(), "version", 0))
                .andExpect(status().isNotFound());
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from knowledge.regulation where id=?",
                                String.class,
                                id))
                .isEqualTo("CURRENT");
    }

    @Test
    @DisplayName("AC-KB-004 原卷无标准答案，服务端按原版多选集合评分")
    void paper() throws Exception {
        String category =
                "T"
                        + UUID.randomUUID()
                                .toString()
                                .replace("-", "")
                                .substring(0, 10)
                                .toUpperCase(Locale.ROOT);
        authzJdbc.update(
                "insert into sys.cfg_dict_type(code,name,module_code,hierarchical) values('QUESTION_CATEGORY','虚构题目分类','knowledge',false) on conflict(code) do nothing");
        authzJdbc.update(
                "insert into sys.cfg_dict_item(type_code,code,name,enabled) values('QUESTION_CATEGORY',?,'虚构选择题',true)",
                category);
        authzJdbc.update(
                """
            insert into knowledge.question(category,kind,stem,choices,answer,explanation,created_by)
            values(?,'MULTIPLE','选择两项','["甲","乙","丙"]','["0","2"]','标准答案解析',?)
            """,
                category,
                actor);
        var paper = bank.draw(List.of(new QuestionBankApi.DrawRule(category, 1)));
        assertThat(objectMapper.writeValueAsString(paper))
                .doesNotContain("answer", "explanation", "标准答案解析");
        var q = paper.questions().getFirst();
        assertThat(bank.score(paper.id(), Map.of(q.id(), List.of("2", "0")))).isEqualTo(100);
        assertThat(bank.score(paper.id(), Map.of(q.id(), List.of("0")))).isZero();
    }

    @Test
    @DisplayName("AC-KB-001 受控文档换版后同一文号仍可逐版回读，旧版不得再派生")
    void revisions() throws Exception {
        var first = document("MANUAL");
        authzJdbc.update(
                "update knowledge.document_version set status='PUBLISHED' where id=?", first);
        String number =
                authzJdbc.queryForObject(
                        "select number from knowledge.document_version where id=?",
                        String.class,
                        first);
        var change =
                Map.of(
                        "previousId",
                        first,
                        "number",
                        number,
                        "category",
                        "MANUAL",
                        "title",
                        "修订说明书",
                        "body",
                        "新正文",
                        "effective",
                        "2024-01-01",
                        "changeNote",
                        "第二版",
                        "audience",
                        Map.of("everyone", true));
        send("documents", change).andExpect(status().isOk());
        send("documents", change).andExpect(status().isConflict());
        authzJdbc.update(
                "update knowledge.document_version set status='SUPERSEDED' where id=?", first);
        authzJdbc.update(
                "update knowledge.document_version set status='PUBLISHED' where number=? and revision=2",
                number);
        var old =
                mockMvc.perform(get(ROOT + "documents/" + first).session(session))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(
                        objectMapper
                                .readTree(old.getResponse().getContentAsByteArray())
                                .path("body")
                                .asText())
                .isEqualTo("阅读原件");
        send("documents", change).andExpect(status().isConflict());
    }

    @Test
    @DisplayName("AC-KB-004 批量编题中一题答案越界，整个批次不落库")
    void batchRollback() throws Exception {
        var stem = UUID.randomUUID().toString();
        var row =
                Map.of(
                        "category",
                        "SAFETY_GENERAL",
                        "kind",
                        "SINGLE",
                        "stem",
                        stem,
                        "choices",
                        List.of("甲", "乙"),
                        "answer",
                        List.of("0"),
                        "explanation",
                        "虚构示例");
        var wrong = new HashMap<String, Object>(row);
        wrong.put("answer", List.of("2"));
        send("questions/batch", Map.of("items", List.of(row, wrong)))
                .andExpect(status().isBadRequest());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from knowledge.question where stem=?",
                                Integer.class,
                                stem))
                .isZero();
    }

    @Test
    @DisplayName("AC-KB-007 没有可读规程来源时禁止发起宣贯")
    void unknownSource() throws Exception {
        send(
                        "read-campaigns",
                        Map.of(
                                "sourceType",
                                "PROC",
                                "sourceId",
                                UUID.randomUUID(),
                                "due",
                                "2099-01-01",
                                "mandatory",
                                true,
                                "audience",
                                Map.of("everyone", true)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("AC-KB-008 未发布的视频不得作为界面帮助")
    void draftHelp() throws Exception {
        var id = document("SYS_HELP");
        send("help-topics", Map.of("page", "app.inspection.execute", "documentId", id))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("AC-KB-009 无权阅读的说明不能代为关闭")
    void release() throws Exception {
        send("release-notes/" + UUID.randomUUID() + "/actions/mark-read", Map.of())
                .andExpect(status().isNotFound());
    }
}
