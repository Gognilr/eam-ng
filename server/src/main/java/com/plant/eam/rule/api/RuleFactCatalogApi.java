package com.plant.eam.rule.api;

import com.plant.eam.common.module.ModuleRuleFactDef;
import java.util.List;

/** Read-only fact catalog for modules that evaluate P2 conditions for a document type. */
public interface RuleFactCatalogApi {
    List<ModuleRuleFactDef> factsForDocType(String docType);
}
