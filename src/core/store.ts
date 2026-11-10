/**
 * 极简订阅式状态容器。
 *
 * 为什么不用 Redux/Zustand：面板只有三个视图共享一份状态，几十行就够，
 * 而且注入脚本对体积敏感（NFR-08）。
 */

import { emptySummary, type Homework, type ScanSummary } from "./types";

/** 面板阶段机（《开发文档》§4.10）。v1 只用到 idle / scanning / ready / error。 */
export type Phase = "idle" | "scanning" | "solving" | "ready" | "filling" | "done" | "error";

export type LogLevel = "debug" | "info" | "warn" | "error";

export interface LogEntry {
  ts: number;
  level: LogLevel;
  msg: string;
}

export interface AppState {
  phase: Phase;
  homeworks: Homework[];
  summary: ScanSummary;
  logs: LogEntry[];
  /** 最近一次失败的可读原因；成功时清空。 */
  lastError?: string;
}

/** 日志区上限，防止长时间运行把内存吃满。 */
export const MAX_LOGS = 500;

export interface Store<T extends object> {
  /** 读取当前快照（只读引用，调用方不得改写）。 */
  get(): Readonly<T>;
  /** 合并式更新，仅在字段真的变化时通知订阅者。 */
  set(patch: Partial<T>): void;
  /** 订阅；返回取消订阅函数。订阅时立即用当前快照回调一次。 */
  subscribe(fn: (state: Readonly<T>) => void): () => void;
}

function changed<T extends object>(prev: T, next: T): boolean {
  const keys = new Set([...Object.keys(prev), ...Object.keys(next)]);
  for (const key of keys) {
    if (!Object.is((prev as Record<string, unknown>)[key], (next as Record<string, unknown>)[key])) {
      return true;
    }
  }
  return false;
}

export function createStore<T extends object>(initial: T): Store<T> {
  let state: T = initial;
  const listeners = new Set<(s: Readonly<T>) => void>();

  return {
    get: () => state,
    set(patch) {
      const next = { ...state, ...patch };
      if (!changed(state, next)) return;
      state = next;
      for (const fn of [...listeners]) fn(state);
    },
    subscribe(fn) {
      listeners.add(fn);
      fn(state);
      return () => {
        listeners.delete(fn);
      };
    },
  };
}

export const appStore = createStore<AppState>({
  phase: "idle",
  homeworks: [],
  summary: emptySummary(),
  logs: [],
});

/** 追加一条日志（保留最近 MAX_LOGS 条）。 */
export function pushLog(level: LogLevel, msg: string): void {
  const prev = appStore.get().logs;
  const next = [...prev, { ts: Date.now(), level, msg }];
  appStore.set({ logs: next.length > MAX_LOGS ? next.slice(next.length - MAX_LOGS) : next });
}
