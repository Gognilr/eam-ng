package com.plant.eam.approval.spike;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.support.MockMvcTestConfiguration;
import com.plant.eam.support.NoTestUsersConfiguration;
import com.plant.eam.support.PostgresTestSupport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.dromara.warm.flow.core.dto.DefJson;
import org.dromara.warm.flow.core.dto.FlowParams;
import org.dromara.warm.flow.core.dto.NodeJson;
import org.dromara.warm.flow.core.dto.SkipJson;
import org.dromara.warm.flow.core.entity.Definition;
import org.dromara.warm.flow.core.entity.Instance;
import org.dromara.warm.flow.core.entity.Task;
import org.dromara.warm.flow.core.enums.SkipType;
import org.dromara.warm.flow.core.service.DefService;
import org.dromara.warm.flow.core.service.InsService;
import org.dromara.warm.flow.core.service.TaskService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@Tag("spike")
@SpringBootTest
@ActiveProfiles("test")
@Import({NoTestUsersConfiguration.class, MockMvcTestConfiguration.class})
class WarmFlowCompatibilitySpikeTest extends PostgresTestSupport {

    @Autowired private DefService defService;

    @Autowired private InsService insService;

    @Autowired private TaskService taskService;

    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("spike-02 Warm-Flow SB4 starter 与 Jackson 3 插件可在锁定框架中启动")
    void warmFlowStarterStartsWithLockedFramework() {
        assertThat(defService).isNotNull();
        assertThat(insService).isNotNull();
        assertThat(taskService).isNotNull();
    }

    @Test
    @DisplayName("spike-02 Warm-Flow 可持久化并完成一个审批节点")
    void warmFlowPersistsAndCompletesOneApprovalNode() throws Exception {
        String unique = UUID.randomUUID().toString().replace("-", "");
        String flowCode = "spike-" + unique;
        String businessId = "b-" + unique;
        String approverId = "u-" + unique;

        DefJson definitionJson =
                new DefJson()
                        .setFlowCode(flowCode)
                        .setFlowName("审批引擎兼容性验证")
                        .setVersion("1")
                        .setModelValue("CLASSICS")
                        .setNodeList(
                                List.of(
                                        node(0, "start", "开始", edge("start", "review")),
                                        node(1, "review", "审批", edge("review", "end")),
                                        node(2, "end", "结束", null)));

        defService.saveDef(definitionJson, false);
        Definition definition = defService.getByFlowCode(flowCode).getFirst();
        assertThat(defService.publish(definition.getId())).isTrue();

        FlowParams startParams =
                FlowParams.build().flowCode(flowCode).handler(approverId).variable(Map.of());
        Instance instance = insService.start(businessId, startParams);
        List<Task> pendingTasks = taskService.getByInsId(instance.getId());
        assertThat(pendingTasks).hasSize(1);

        Instance completed =
                taskService.skip(
                        pendingTasks.getFirst().getId(),
                        FlowParams.build()
                                .skipType(SkipType.PASS.getKey())
                                .message("通过")
                                .variable(Map.of())
                                .handler(approverId));

        assertThat(completed.getFlowStatus()).isNotNull();
        assertThat(taskService.getByInsId(instance.getId())).isEmpty();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from wf.flow_his_task where instance_id = ?",
                                Integer.class,
                                instance.getId()))
                .isGreaterThan(0);
    }

    private static NodeJson node(int type, String code, String name, SkipJson skip) {
        NodeJson node =
                new NodeJson()
                        .setNodeType(type)
                        .setNodeCode(code)
                        .setNodeName(name)
                        .setVersion("1")
                        .setNodeRatio("0");
        return node.setSkipList(skip == null ? List.of() : List.of(skip));
    }

    private static SkipJson edge(String current, String next) {
        return new SkipJson()
                .setNowNodeCode(current)
                .setNextNodeCode(next)
                .setSkipName("通过")
                .setSkipType("PASS");
    }
}
