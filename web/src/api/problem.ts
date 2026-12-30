// HTTP 响应状态，仅用于区分错误回执，不决定业务动作。
export const httpStatus = {
  badRequest: 400,
  unauthorized: 401,
  forbidden: 403,
  notFound: 404,
  conflict: 409,
  unprocessableContent: 422,
  internalServerError: 500,
} as const;

export interface ProblemDetail {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  code?: string;
  instance?: string;
  errors?: Record<string, string[]>;
}

export class ApiError extends Error {
  readonly status: number;
  readonly problem?: ProblemDetail;

  constructor(status: number, problem?: ProblemDetail) {
    super(problem?.detail ?? problem?.title ?? `请求失败（${status}）`);
    this.name = "ApiError";
    this.status = status;
    this.problem = problem;
  }
}

export function problemFrom(value: unknown): ProblemDetail | undefined {
  if (typeof value !== "object" || value === null) return undefined;
  const candidate = value as ProblemDetail;
  return typeof candidate.detail === "string" || typeof candidate.title === "string"
    ? candidate
    : undefined;
}

export function errorMessage(error: unknown): string {
  if (error instanceof Error) return error.message;
  return "操作失败，请稍后重试。";
}
