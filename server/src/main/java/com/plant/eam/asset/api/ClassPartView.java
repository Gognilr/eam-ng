package com.plant.eam.asset.api;

import com.plant.eam.lifecycle.api.ActionInfo;
import java.util.List;

/** 部位维护详情；可执行动作由服务器按当前授权计算。 */
public record ClassPartView(ClassPartRef part, List<ActionInfo> availableActions) {
    public ClassPartView {
        availableActions = List.copyOf(availableActions);
    }
}
