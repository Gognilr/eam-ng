package com.plant.eam.notify.api;

import com.plant.eam.authz.api.MenuCatalog;
import com.plant.eam.authz.api.MenuDefinition;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class NotifyMenuCatalog implements MenuCatalog {

    @Override
    public List<MenuDefinition> menus() {
        return List.of(
                new MenuDefinition(
                        "notify:messages:list",
                        "notify",
                        null,
                        "消息",
                        "/notify/messages",
                        null,
                        null,
                        0));
    }
}
