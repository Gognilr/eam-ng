package com.plant.eam.rule.app;

import com.plant.eam.common.module.ModuleRuleFactDef;
import com.plant.eam.common.module.ModuleRuleOutputDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.RuleFactType;
import com.plant.eam.common.module.RuleHitPolicy;
import com.plant.eam.common.module.RuleOutputType;
import com.plant.eam.rule.spi.RuleSetTypeContributor;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** P5 技术示例规则类型，只在开发和测试环境登记。 */
@Component
@Profile({"dev", "test"})
class DemoRuleSetTypeContributor implements RuleSetTypeContributor {

    private static final ModuleRuleSetTypeDef DEMO_APPROVAL_FLOW =
            new ModuleRuleSetTypeDef(
                    "DEMO_APPROVAL_FLOW",
                    "行走骨架审批流选择",
                    "DEMO_REQ",
                    List.of(
                            new ModuleRuleFactDef(
                                    "title", "标题", RuleFactType.STRING, null, "单据", null, null),
                            new ModuleRuleFactDef(
                                    "ownerOrgId", "所属组织", RuleFactType.ORG, null, "组织", null, null),
                            new ModuleRuleFactDef(
                                    "applicantOrgId",
                                    "申请人组织",
                                    RuleFactType.ORG,
                                    null,
                                    "组织",
                                    null,
                                    null),
                            new ModuleRuleFactDef(
                                    "applicantUserId",
                                    "申请人账号编号",
                                    RuleFactType.STRING,
                                    null,
                                    "人员",
                                    null,
                                    null),
                            new ModuleRuleFactDef(
                                    "approverUserId",
                                    "审批人账号编号",
                                    RuleFactType.STRING,
                                    null,
                                    "人员",
                                    null,
                                    null)),
                    List.of(
                            new ModuleRuleOutputDef(
                                    "flowCode",
                                    "审批流编码",
                                    RuleOutputType.FLOW_CODE,
                                    true,
                                    null,
                                    false,
                                    null)),
                    Set.of(RuleHitPolicy.FIRST),
                    RuleHitPolicy.FIRST,
                    "P5 第 2.3 节");

    @Override
    public List<ModuleRuleSetTypeDef> ruleSetTypes() {
        return List.of(DEMO_APPROVAL_FLOW);
    }
}
