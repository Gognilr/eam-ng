package com.plant.eam.pm.app;

import com.plant.eam.schedule.api.DueItem;
import com.plant.eam.schedule.spi.DueHandler;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
class DueHandlers {
    private record Handler(String ownerType, ObjectProvider<DueDesk> desk) implements DueHandler {
        public void onDue(List<DueItem> items) {
            desk.getObject().onDue(items);
        }
    }

    @Bean
    DueHandler preventiveDue(ObjectProvider<DueDesk> d) {
        return new Handler("PM_ITEM", d);
    }

    @Bean
    DueHandler refillDue(ObjectProvider<DueDesk> d) {
        return new Handler("LUBE_REFILL", d);
    }

    @Bean
    DueHandler changeDue(ObjectProvider<DueDesk> d) {
        return new Handler("LUBE_CHANGE", d);
    }
}
