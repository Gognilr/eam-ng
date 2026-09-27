package com.plant.eam.authz.api;

import java.util.UUID;

public interface DataScopeChecker {
    void requireRead(String docType, UUID docId);

    void requireWrite(String docType, UUID docId);
}
