package com.plant.eam.sync.app;

import static org.mockito.Mockito.when;

import com.plant.eam.common.module.SyncOperationHandler;
import com.plant.eam.support.DemoScenarioSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** 仅测试使用，供场景直接复用包内请求摘要与受控处理器。 */
public abstract class SyncOperationTestSupport extends DemoScenarioSupport {
    @Autowired private SyncRequestHasher hasher;
    @MockitoBean private SyncProviderRegistry providers;

    protected String digest(SyncContracts.OperationCommand command) {
        return hasher.sha256(command);
    }

    protected void bindHandler(SyncOperationHandler handler) {
        when(providers.operation("demo.test", "EX_PAD"))
                .thenReturn(new SyncProviderRegistry.OperationBinding("demo", handler));
    }
}
