package com.plant.eam.audit.spi;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** 同一单据可多次签认。只取签名号对应的不可变原文，缺失时不以最新一次替代。 */
public interface HistoricalSignableContentProvider extends SignableContentProvider {
    JsonNode signedContent(UUID docId, String purpose, UUID signatureId);
}
