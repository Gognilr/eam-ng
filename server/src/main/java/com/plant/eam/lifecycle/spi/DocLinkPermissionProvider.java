package com.plant.eam.lifecycle.spi;

import com.plant.eam.lifecycle.api.DocRef;

public interface DocLinkPermissionProvider {
    String docType();

    String permissionCode(DocRef source);
}
