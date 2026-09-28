package com.plant.eam.approval.api;

import com.plant.eam.authz.api.MenuCatalog;
import com.plant.eam.authz.api.MenuDefinition;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ApprovalMenuCatalog implements MenuCatalog {

    @Override
    public List<MenuDefinition> menus() {
        return List.of(
                new MenuDefinition(
                        "approval:todo:list",
                        "approval",
                        null,
                        "我的待办",
                        "/approval/todo",
                        null,
                        null,
                        0),
                new MenuDefinition(
                        "approval:flow:list",
                        "approval",
                        null,
                        "审批流管理",
                        "/approval/flows",
                        null,
                        "sys:flow:view",
                        10));
    }
}
