package com.plant.eam.print.api;

import java.util.UUID;

public interface PrintApi {
    PrintModelView model(String templateCode, UUID docId);
}
