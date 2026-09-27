package com.plant.eam.demo.api;

import com.plant.eam.authz.api.PermissionCatalog;
import com.plant.eam.authz.api.PermissionDef;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile({"dev", "test"})
public class DemoPermissionCatalog implements PermissionCatalog {

    @Override
    public List<PermissionDef> permissions() {
        return List.of(
                new PermissionDef("demo:request:create", "demo", "新建示例单据", "ACTION"),
                new PermissionDef("demo:request:view", "demo", "查看示例单据", "ACTION"),
                new PermissionDef("demo:request:submit", "demo", "提交示例单据", "ACTION"),
                new PermissionDef("demo:request:approve", "demo", "审批示例单据", "ACTION"));
    }
}
