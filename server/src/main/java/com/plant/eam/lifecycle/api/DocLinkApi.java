package com.plant.eam.lifecycle.api;

import java.util.List;
import java.util.UUID;

public interface DocLinkApi {
    void link(DocRef from, DocRef to, LinkType type);

    List<DocLink> linksFrom(String docType, UUID docId);

    List<DocLink> linksTo(String docType, UUID docId);
}
