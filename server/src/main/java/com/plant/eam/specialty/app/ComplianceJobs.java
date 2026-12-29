package com.plant.eam.specialty.app;

import java.time.LocalTime;
import org.springframework.context.annotation.*;
import org.springframework.beans.factory.ObjectProvider;
import com.github.kagkarlsson.scheduler.task.helper.*;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;

@Configuration(proxyBeanMethods=false)
class ComplianceJobs {
    @Bean RecurringTask<Void> complianceReminders(ObjectProvider<CompliancePlans> plans){
        return Tasks.recurring("specialty.compliance-remind",Schedules.daily(ComplianceStore.ZONE,LocalTime.of(7,0)))
            .execute((i,c)->{
                RuntimeException failure=null;
                for(var task:plans.getObject().pending())try{plans.getObject().scan(task);}
                catch(RuntimeException e){failure=e;}
                if(failure!=null)throw failure;
            });
    }
}
