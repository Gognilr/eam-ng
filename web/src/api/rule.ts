import type { components } from "./generated/schema";
import { client, unwrap } from "./client";

export type RuleSetType = components["schemas"]["ModuleRuleSetTypeDef"];
export type RuleSetDetail = components["schemas"]["RuleSetDetail"];
export type RuleVersionView = components["schemas"]["RuleVersionView"];
export type RuleDecisionView = components["schemas"]["RuleDecisionView"];
export type RuleSimulationJobView = components["schemas"]["RuleSimulationJobView"];
export type RuleSimulationDifference = components["schemas"]["RuleSimulationDifference"];
export type RuleSimulationDifferencesPage = components["schemas"]["PageResultRuleSimulationDifference"];
export type RuleDecision = components["schemas"]["Decision"];

export function listRuleTypes(): Promise<RuleSetType[]> {
  return client.GET("/api/v1/rule/types").then(unwrap);
}

export function getRuleSet(typeCode: string): Promise<RuleSetDetail> {
  return client
    .GET("/api/v1/rule/sets/{typeCode}", { params: { path: { typeCode } } })
    .then(unwrap);
}

export function createRuleVersion(
  typeCode: string,
  body: components["schemas"]["CreateVersionRequest"],
): Promise<RuleVersionView> {
  return client
    .POST("/api/v1/rule/sets/{typeCode}/versions", { params: { path: { typeCode } }, body })
    .then(unwrap);
}

export function updateRuleVersion(
  id: string,
  body: components["schemas"]["UpdateRuleVersionRequest"],
): Promise<RuleVersionView> {
  return client.PUT("/api/v1/rule/versions/{id}", { params: { path: { id } }, body }).then(unwrap);
}

export function validateRuleVersion(id: string): Promise<components["schemas"]["RuleVersionValidationView"]> {
  return client
    .POST("/api/v1/rule/versions/{id}/actions/validate", { params: { path: { id } } })
    .then(unwrap);
}

export function simulateRuleVersion(
  id: string,
  body: components["schemas"]["SingleSimulationRequest"],
): Promise<RuleDecision> {
  return client
    .POST("/api/v1/rule/versions/{id}/actions/simulate", { params: { path: { id } }, body })
    .then(unwrap);
}

export function createRuleBatchSimulation(id: string): Promise<RuleSimulationJobView> {
  return client
    .POST("/api/v1/rule/versions/{id}/actions/batch-simulate", { params: { path: { id } } })
    .then(unwrap);
}

export function publishRuleVersion(
  id: string,
  body: components["schemas"]["PublishRuleVersionRequest"],
): Promise<RuleVersionView> {
  return client
    .POST("/api/v1/rule/versions/{id}/actions/publish", { params: { path: { id } }, body })
    .then(unwrap);
}

export function getRuleSimulation(id: string): Promise<RuleSimulationJobView> {
  return client.GET("/api/v1/rule/simulations/{id}", { params: { path: { id } } }).then(unwrap);
}

export function getRuleSimulationDifferences(
  id: string,
  page = 1,
  size = 20,
): Promise<RuleSimulationDifferencesPage> {
  return client
    .GET("/api/v1/rule/simulations/{id}/differences", {
      params: { path: { id }, query: { page, size } },
    })
    .then(unwrap);
}

export function getRuleDecisions(docType: string, docId: string): Promise<RuleDecisionView[]> {
  return client
    .GET("/api/v1/rule/decisions", { params: { query: { docType, docId } } })
    .then(unwrap);
}
