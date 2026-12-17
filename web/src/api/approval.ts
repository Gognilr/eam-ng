import type { components } from "./generated/schema";
import { client, requireOk, unwrap } from "./client";

export type ApprovalTask = components["schemas"]["ApprovalTaskView"];
export type ApprovalCc = components["schemas"]["ApprovalCcView"];
export type ApprovalDelegation = components["schemas"]["ApprovalDelegationView"];
export type ApprovalFlow = components["schemas"]["ApprovalFlowDraftView"];
export type ApprovalFlowDefinition = components["schemas"]["ApprovalFlowDefinition"];
export type ApprovalSimulation = components["schemas"]["ApprovalFlowSimulation"];
export type ApprovalStuckTask = components["schemas"]["ApprovalStuckTaskView"];
export type ApprovalUserOption = components["schemas"]["UserOptionRef"];

export function listTodos(): Promise<components["schemas"]["TodoPage"]> {
  return listCurrentTodos();
}

export function listCurrentTodos(options?: { signal: AbortSignal; cache: RequestCache }): Promise<components["schemas"]["TodoPage"]> {
  return client.GET("/api/v1/approval/todo", options).then(unwrap);
}

export function listDone(): Promise<components["schemas"]["TodoPage"]> {
  return client.GET("/api/v1/approval/done").then(unwrap);
}

export function listCc(): Promise<components["schemas"]["CcPage"]> {
  return client.GET("/api/v1/approval/cc").then(unwrap);
}

export function getInstance(id: string): Promise<components["schemas"]["ApprovalInstanceView"]> {
  return client.GET("/api/v1/approval/instances/{id}", { params: { path: { id } } }).then(unwrap);
}

export function approveTask(
  id: string,
  body: components["schemas"]["ApproveRequest"],
): Promise<void> {
  return client
    .POST("/api/v1/approval/tasks/{id}/actions/approve", { params: { path: { id } }, body })
    .then(requireOk);
}

export function rejectTask(
  id: string,
  body: components["schemas"]["RejectRequest"],
): Promise<void> {
  return client
    .POST("/api/v1/approval/tasks/{id}/actions/reject", { params: { path: { id } }, body })
    .then(requireOk);
}

export function returnTask(
  id: string,
  body: components["schemas"]["ReturnRequest"],
): Promise<void> {
  return client
    .POST("/api/v1/approval/tasks/{id}/actions/return", { params: { path: { id } }, body })
    .then(requireOk);
}

export function transferTask(
  id: string,
  body: components["schemas"]["TransferRequest"],
): Promise<void> {
  return client
    .POST("/api/v1/approval/tasks/{id}/actions/transfer", { params: { path: { id } }, body })
    .then(requireOk);
}

export function addSigners(
  id: string,
  body: components["schemas"]["AddSignRequest"],
): Promise<void> {
  return client
    .POST("/api/v1/approval/tasks/{id}/actions/add-sign", { params: { path: { id } }, body })
    .then(requireOk);
}

export function listDelegations(signal?: AbortSignal): Promise<ApprovalDelegation[]> {
  return client.GET("/api/v1/approval/delegations", { signal }).then(unwrap);
}

export function createDelegation(
  body: components["schemas"]["CreateDelegationRequest"],
): Promise<ApprovalDelegation> {
  return client.POST("/api/v1/approval/delegations", { body }).then(unwrap);
}

export function updateDelegation(
  id: string,
  body: components["schemas"]["UpdateDelegationRequest"],
): Promise<ApprovalDelegation> {
  return client.PUT("/api/v1/approval/delegations/{id}", { params: { path: { id } }, body }).then(unwrap);
}

export function listFlows(): Promise<ApprovalFlow[]> {
  return client.GET("/api/v1/approval/flows").then(unwrap);
}

export function getFlow(flowCode: string): Promise<ApprovalFlow> {
  return client.GET("/api/v1/approval/flows/{flowCode}", { params: { path: { flowCode } } }).then(unwrap);
}

export function saveFlow(
  flowCode: string,
  body: components["schemas"]["SaveDraftRequest"],
): Promise<ApprovalFlow> {
  return client
    .PUT("/api/v1/approval/flows/{flowCode}", { params: { path: { flowCode } }, body })
    .then(unwrap);
}

export function publishFlow(
  flowCode: string,
  body: components["schemas"]["PublishRequest"],
): Promise<ApprovalFlow> {
  return client
    .POST("/api/v1/approval/flows/{flowCode}/actions/publish", {
      params: { path: { flowCode } },
      body,
    })
    .then(unwrap);
}

export function simulateFlow(
  flowCode: string,
  body: components["schemas"]["SimulateRequest"],
): Promise<ApprovalSimulation> {
  return client
    .POST("/api/v1/approval/flows/{flowCode}/actions/simulate", {
      params: { path: { flowCode } },
      body,
    })
    .then(unwrap);
}

export function listStuckTasks(): Promise<ApprovalStuckTask[]> {
  return client.GET("/api/v1/approval/admin/stuck").then(unwrap);
}

export function listApprovalUserOptions(): Promise<ApprovalUserOption[]> {
  return client.GET("/api/v1/approval/admin/users/options").then(unwrap);
}

export function reassignTask(
  id: string,
  body: components["schemas"]["ReassignRequest"],
): Promise<void> {
  return client
    .POST("/api/v1/approval/admin/tasks/{id}/actions/reassign", { params: { path: { id } }, body })
    .then(requireOk);
}
