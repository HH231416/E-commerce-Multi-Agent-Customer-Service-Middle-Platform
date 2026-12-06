import { createSseParser } from "../api/sse";
import type { RunEvent } from "./types";

const base = `${import.meta.env.VITE_API_BASE ?? ""}/api/v1`;
let token = "";
export class ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
    detail: string,
  ) {
    super(detail);
  }
}
export function clearCsrf() {
  token = "";
}
async function csrf() {
  const response = await fetch(`${base}/auth/csrf`, {
    credentials: "same-origin",
  });
  if (!response.ok) throw new Error("无法建立安全会话");
  token = ((await response.json()) as { token: string }).token;
}
export async function api<T>(
  path: string,
  options: { method?: string; body?: unknown; signal?: AbortSignal } = {},
): Promise<T> {
  const method = options.method ?? "GET";
  if (method !== "GET" && !token) await csrf();
  const headers: Record<string, string> = {};
  if (method !== "GET") headers["X-CSRF-TOKEN"] = token;
  if (options.body !== undefined) headers["Content-Type"] = "application/json";
  const response = await fetch(`${base}${path}`, {
    method,
    headers,
    body: options.body === undefined ? undefined : JSON.stringify(options.body),
    credentials: "same-origin",
    signal: options.signal,
  });
  if (!response.ok) {
    const error = (await response.json().catch(() => ({}))) as {
      code?: string;
      detail?: string;
    };
    if (
      response.status === 401 &&
      path !== "/auth/login" &&
      path !== "/auth/me"
    )
      window.dispatchEvent(new Event("platform:unauthorized"));
    if (response.status === 403) token = "";
    throw new ApiError(
      response.status,
      error.code ?? "request_failed",
      error.detail ?? `请求失败（${response.status}）`,
    );
  }
  const raw = await response.text();
  return (raw ? JSON.parse(raw) : undefined) as T;
}
export const post = <T>(path: string, body: unknown = {}) =>
  api<T>(path, { method: "POST", body });
export async function upload<T>(path: string, data: FormData): Promise<T> {
  if (!token) await csrf();
  const response = await fetch(`${base}${path}`, {
    method: "POST",
    headers: { "X-CSRF-TOKEN": token },
    credentials: "same-origin",
    body: data,
  });
  const body = await response.json();
  if (!response.ok)
    throw new ApiError(response.status, body.code, body.detail ?? "上传失败");
  return body as T;
}

/** 运行游标同时检查 run 与会话模式，避免旧连接污染新会话。 */
export class StreamCursor {
  sequence = 0;
  terminal = false;
  constructor(
    public runId: string,
    public modeVersion: number,
  ) {}
  accept(event: RunEvent) {
    if (
      event.runId !== this.runId ||
      event.modeVersion !== this.modeVersion ||
      event.sequence <= this.sequence ||
      this.terminal
    )
      return false;
    this.sequence = event.sequence;
    this.terminal = ["run.completed", "run.failed", "run.cancelled"].includes(
      event.type,
    );
    return true;
  }
}
export async function consumeRun(
  runId: string,
  modeVersion: number,
  signal: AbortSignal,
  receive: (event: RunEvent) => void,
) {
  const cursor = new StreamCursor(runId, modeVersion);
  for (
    let attempt = 0;
    attempt < 6 && !signal.aborted && !cursor.terminal;
    attempt++
  ) {
    const response = await fetch(
      `${base}/runs/${encodeURIComponent(runId)}/events?after=${cursor.sequence}`,
      {
        credentials: "same-origin",
        signal,
        headers: { Accept: "text/event-stream" },
      },
    );
    if (!response.ok || !response.body)
      throw new Error("无法读取处理进度，请刷新查看结果");
    const parser = createSseParser((event) => {
      const data = event.data as RunEvent;
      if (data && cursor.accept(data)) receive(data);
    });
    const reader = response.body.getReader(),
      decoder = new TextDecoder();
    try {
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        parser.push(decoder.decode(value, { stream: true }));
      }
      parser.push(decoder.decode());
      parser.flush();
    } finally {
      reader.releaseLock();
    }
    if (!cursor.terminal) {
      const final = await api<{ status: string }>(`/runs/${runId}`, { signal });
      if (["COMPLETED", "FAILED", "CANCELLED"].includes(final.status))
        return final.status;
      await new Promise<void>((resolve) => {
        const timer = setTimeout(resolve, Math.min(250 * 2 ** attempt, 3000));
        signal.addEventListener(
          "abort",
          () => {
            clearTimeout(timer);
            resolve();
          },
          { once: true },
        );
      });
    }
  }
  if (!cursor.terminal && !signal.aborted)
    throw new Error("连接中断，任务可能仍在处理，请刷新查询状态");
}
