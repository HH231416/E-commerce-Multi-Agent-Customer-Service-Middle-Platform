import { describe, expect, it } from "vitest";
import { StreamCursor } from "./api";
import type { RunEvent } from "./types";

const event = (sequence: number, extra: Partial<RunEvent> = {}): RunEvent => ({
  runId: "run-1",
  conversationId: "conversation-1",
  modeVersion: 2,
  sequence,
  type: "run.progress",
  payload: { status: "核验订单" },
  ...extra,
});
describe("持久事件游标", () => {
  it("重连后跳过重复与乱序事件", () => {
    const cursor = new StreamCursor("run-1", 2);
    expect(cursor.accept(event(1))).toBe(true);
    expect(cursor.accept(event(1))).toBe(false);
    expect(cursor.accept(event(3))).toBe(true);
    expect(cursor.accept(event(2))).toBe(false);
    expect(cursor.sequence).toBe(3);
  });
  it("拒绝其他运行和接待模式的迟到结果", () => {
    const cursor = new StreamCursor("run-1", 2);
    expect(cursor.accept(event(1, { runId: "old-run" }))).toBe(false);
    expect(cursor.accept(event(1, { modeVersion: 1 }))).toBe(false);
    expect(cursor.sequence).toBe(0);
  });
  it("仅明确终止事件标记完成，终态后不再接受正文", () => {
    const cursor = new StreamCursor("run-1", 2);
    cursor.accept(event(1));
    expect(cursor.terminal).toBe(false);
    expect(cursor.accept(event(2, { type: "run.completed" }))).toBe(true);
    expect(cursor.terminal).toBe(true);
    expect(cursor.accept(event(3, { type: "answer.delta" }))).toBe(false);
  });
});
