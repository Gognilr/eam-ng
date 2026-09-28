package com.plant.eam.lifecycle.app;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.lifecycle.api.StateLogApi;
import com.plant.eam.lifecycle.api.StateLogEntry;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LifecycleQueryService {

    private final DataScopeChecker dataScopeChecker;
    private final StateLogApi stateLogApi;

    public LifecycleQueryService(DataScopeChecker dataScopeChecker, StateLogApi stateLogApi) {
        this.dataScopeChecker = dataScopeChecker;
        this.stateLogApi = stateLogApi;
    }

    @Transactional(readOnly = true)
    public List<StateLogEntry> stateLogs(String docType, UUID docId) {
        dataScopeChecker.requireRead(docType, docId);
        return stateLogApi.forDocument(docType, docId);
    }
}
