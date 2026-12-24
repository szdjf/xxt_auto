/**
 * 平台桥：注入脚本 ↔ 宿主。
 *
 * 两种宿主：
 * 1) Android 壳：WebView 通过 addJavascriptInterface 暴露 `window.XXT`；
 *    - `report(json)`：注入脚本 → 宿主（上报）
 *    - `call(cmd, arg)`：宿主 → 注入脚本（命令，M2.4 起需要）
 * 2) 浏览器油猴：只打 console。
 *
 * 安全性：`call` 只暴露**白名单命令**，宿主不能注入任意 JS 执行。
 */

interface XxtBridge {
  report?: (json: string) => void;
  call?: (cmd: string, arg: string) => void;
}

function bridge(): XxtBridge | undefined {
  const w = window as unknown as { XXT?: XxtBridge };
  return w.XXT;
}

export function hasBridge(): boolean {
  return typeof bridge()?.report === "function";
}

/** 宿主能不能下发命令（Android 壳支持）。 */
export function canCall(): boolean {
  return typeof bridge()?.call === "function";
}

export interface BridgeMessage {
  kind:
    | "loaded"
    | "probe"
    | "log"
    | "error"
    | "paper"
    | "filled"
    | "submitted"
    | "captcha"
    | "shuakeCourses"
    | "shuakeChapters"
    | "shuakeTasks"
    | "shuakeSpeed"
    /** 上报加速的步长回执（4.3.25，隐藏旋钮）。 */
    | "shuakeStep"
    | "shuakeNext"
    /** 2026-12-21：本机「进度底」快照（宿主落盘用）；回灌结果条数。 */
    | "shuakeFloors"
    | "shuakeSeedFloors"
    /**
     * NATIVE 注入页没有「下一节」按钮时，请求宿主切章
     * （2026-11-13 补类型：宿主 AppState 早就在处理，只是 TS 联合类型漏了）。
     */
    | "shuakeNeedNext"
    /** 图书阅读任务点（type=read）：请求宿主打开 `/mooc-ans/course/<bookId>.html`。 */
    | "shuakeOpenRead"
    /** 阅读器本轮翻阅满 10 分钟 → 宿主回刷课页核对任务点。 */
    | "shuakeReadRoundDone"
    /** FR-09c：本节还有未完成的章节测验，交给宿主随课做题（2026-12-16）。 */
    | "shuakeNeedWork"
    /** FR-09c：宿主复查本节 Work 任务点的返回结果。 */
    | "shuakeWorkTasks"
    /** FR-09c：checkWorkState 的结构化限次/限时结果。 */
    | "workState"
    /**
     * **混淆字体认字请求**（2026-12-17 加）。
     *
     * `image` 是把 `.font-cxsecret` 假字用页面字体画出来的编号字形图（PNG base64），
     * `chars` 是这些假字的顺序串。宿主用视觉模型认字后回命令
     * `shuakeOcrMap`（`{"map":{"假字":"真字"}}`）。
     */
    | "shuakeOcr"
    | "shuakeScroll"
    /** 「交完还能不能改」的探测结果（2026-11-04）。 */
    | "modifiable"
    /** 学习通图形验证码的图片（base64），2026-11-06 加。 */
    | "verifyCaptchaImage"
    /** 验证码已提交，等跳转（2026-11-06）。 */
    | "verifyCaptchaSubmitted"
    /** 当前页面结构 dump（2026-11-06 诊断用）。 */
    | "pageDump"
    /** 本地签到结果（2026-12-21，v4.4.0）。 */
    | "signResult";
  [key: string]: unknown;
}

/** 发一条上报。任何异常都不允许影响页面本身。 */
export function report(msg: BridgeMessage): void {
  const b = bridge();
  if (typeof b?.report !== "function") return;
  try {
    b.report(JSON.stringify(msg));
  } catch {
    // 上报失败绝不能打断页面
  }
}

export function reportLog(level: "debug" | "info" | "warn" | "error", message: string): void {
  if (hasBridge()) {
    report({ kind: "log", level, msg: message });
  } else if (level !== "debug") {
    console.log(`[xxt_auto][${level}] ${message}`);
  }
}

// ── 命令通道 ─────────────────────────────────────────────

export type CommandHandler = (arg: unknown) => void | Promise<void>;

const handlers = new Map<string, CommandHandler>();

/** 注册一个命令（宿主通过 `call(cmd, argJson)` 触发）。 */
export function registerCommand(name: string, fn: CommandHandler): void {
  handlers.set(name, fn);
}

/**
 * 接收宿主的命令调用。
 *
 * ⚠️ `addJavascriptInterface` 暴露的对象**任何页面都能调**，
 * 所以这里必须有白名单：未知命令直接忽略，且参数当不可信输入处理。
 */
export function dispatchCommand(cmd: string, argJson: string): string {
  const fn = handlers.get(cmd);
  if (!fn) {
    reportLog("warn", `未知命令被忽略：${cmd}`);
    return "unknown";
  }
  let arg: unknown = null;
  try {
    // ⚠️ 去掉可能的 UTF-8 BOM（Windows 写文件常带 BOM，会让 JSON.parse 直接失败）
    const cleaned = argJson.replace(/^\uFEFF/, "").trim();
    arg = cleaned ? JSON.parse(cleaned) : null;
  } catch {
    reportLog("warn", `命令 ${cmd} 的参数不是合法 JSON`);
    return "bad-arg";
  }
  try {
    const r = fn(arg);
    if (r instanceof Promise) {
      r.catch((e: unknown) => {
        report({ kind: "error", msg: `命令 ${cmd} 失败：${e instanceof Error ? e.message : String(e)}` });
      });
    }
  } catch (e) {
    report({ kind: "error", msg: `命令 ${cmd} 异常：${e instanceof Error ? e.message : String(e)}` });
    return "err";
  }
  /**
   * ⚠️ **必须返回非 null**（2026-12-23 修「每 4 秒补注入 → 切节永不超时」）。
   *
   * 宿主 `WebShell.kt` 用 `evaluateJavascript("window.__xxtDispatch(...)") { result -> ... }`
   * 的回调判活：拿到 `null` / `"null"` 连计 5 次就认为注入脚本失联、触发补注入。
   * 旧版这里返回 void → JS 表达式值 undefined → 回调恒 `"null"` → 每 ~4 秒补注入一次；
   * 每次补注入都会重跑恢复块 `startAuto()`，把 `AUTO_OWNER` / `__xxtAutoTimer` /
   * `logWaitTicks` / `endedDur` / `videoDoneSince` 全部清零 —— 于是片尾后的
   * 12 秒同章等待、30 轮心跳等待永远累不满，视频一遍遍重播、页头不动。
   */
  return "ok";
}

/**
 * 把命令处理器挂到 window 上。
 *
 * 两处都要挂：
 *  - `XXT.call`：Android 壳的 `addJavascriptInterface` 转发到这里；
 *  - `__xxtDispatch`：宿主直接调（也方便 CDP 调试）。
 */
export function installCommandBridge(): void {
  const w = window as unknown as { XXT?: XxtBridge; __xxtDispatch?: (c: string, a: string) => string };
  w.__xxtDispatch = (cmd: string, arg: string) => dispatchCommand(cmd, arg);
  if (!w.XXT) return;
  if (typeof w.XXT.call === "function") return; // 宿主已实现
  w.XXT.call = (cmd: string, arg: string) => dispatchCommand(cmd, arg);
}