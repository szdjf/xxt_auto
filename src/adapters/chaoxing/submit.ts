/**
 * 写答案 + 提交（adapter 层，M3）。
 *
 * ⚠️ **必须逐题提交**（实测 2026-11-03）：
 * 提交表单里的 `questionId` 和 `index` 是**单值字段**，服务端按"当前题"处理。
 * 所以一次 POST 只对应一道题 —— 把两题塞进一个 body 会只认最后一题。
 *
 * 实测暂存（`tempSave=true`）响应：
 *   `{"msg":"success！","answerId":56873372,"stuStatus":0,"status":true}`
 * `status:true` = 成功；`stuStatus` = 提交状态（0 = 未正式提交）。
 *
 * 正式提交是同一个接口、`tempSave=false`。
 */

export interface FillTarget {
  qid: string;
  /** 题型码：0 单选 / 1 多选 / 2 填空 / 3 判断 / 4 简答。 */
  typeCode: string;
  /**
   * 答案字段名（可能多个）。
   *
   * ⚠️ **填空题是多个字段**（实测 2026-11-04）：`answer{qid}1` … `answer{qid}{n}`，
   * 每个空一个，后缀是**空序号**。单选/判断一个（`answer{qid}`），多选一个（`answers{qid}`）。
   */
  answerFields: string[];
  /**
   * 归一化后的答案值：
   * 单选 "A" / 多选 "ABD" / 判断 "true" / **填空 "a|b"（按空位用 | 分隔）**。
   */
  value: string;
}

/**
 * 把答案值写进表单字段。
 *
 * ⚠️ **填空题要按 `|` 拆开，一个空一个字段**（实测 2026-11-04）：
 * `answer{qid}1=第一空`、`answer{qid}2=第二空`。
 * 之前只填 `answer{qid}`（那个字段压根不存在）→ 填空题**全是空**。
 */
export function applyAnswer(body: URLSearchParams, target: FillTarget): void {
  const fields =
    target.answerFields && target.answerFields.length > 0
      ? target.answerFields
      : [`answer${target.qid}`];
  if (fields.length === 1) {
    const only = fields[0];
    if (only) body.set(only, target.value);
    return;
  }
  // 多字段（填空）：按 | 拆值，缺的部分留空
  const parts = target.value.split("|");
  fields.forEach((f, i) => {
    body.set(f, (parts[i] ?? "").trim());
  });
}

export interface SubmitResult {
  ok: boolean;
  /** 服务端原始消息。 */
  msg: string;
  /** 解析出的作答记录 id。 */
  answerId: string | null;
  /**
   * 提交状态（实测 2026-11-04）：
   *   1 = 已暂存（没交分）
   *   3 = 已正式提交（已交分）
   * 这两个值是**交分的判据**，UI 用它决定提示"已暂存"还是"已交分"。
   */
  stuStatus: number | null;
  /** 需要验证码时为 true（此时 `msg` 里含提示）。 */
  needCaptcha: boolean;
  /** 原始响应片段。 */
  raw: string;
}

const SUBMIT_PATH = "/work/phone/doNormalHomeWorkSubmit";

/**
 * **「重做」接口**（2026-11-15 从页面 `redo()` 源码里抠出来的）。
 *
 * ## 背景
 *
 * 已交过的作业（答题页 URL 带 `status=1`）**不能直接提交** ——
 * 服务端一律回「作业已完成，无法提交」。
 *
 * 必须先在详情页点「重做」按钮，它内部执行：
 * ```js
 * $.ajax({
 *   type: "get",
 *   url: _HOST_CP2_ + "/work/phone/redo",
 *   data: { workId, classId, courseId, workAnswerId },
 *   success: function (data) {
 *     if (data.status == 1) gotodo();   // 重置成功 → 跳答题页
 *   }
 * });
 * ```
 *
 * 重置成功后作业状态变回「可做」，之后再提交才会被接受。
 *
 * ## 为什么之前一直失败
 *
 * 「重做」按钮在**详情页**上，而我们的流程是直接跳答题页 —— 从没点过它。
 * 所以 `redoTimes` 是 5（还有次数），但服务端**不知道用户要重做**，
 * 于是任何提交都被当成「已完成作业的非法提交」拒掉。
 */
export const REDO_PATH = "/work/phone/redo";

/** 调「重做」接口把作业状态重置。 */
export async function callRedo(
  answerBaseUrl: string,
  fields: Record<string, string>,
): Promise<{ ok: boolean; msg: string; raw: string }> {
  const base = new URL(answerBaseUrl, location.origin);
  const redoUrl = base.origin + REDO_PATH;

  /**
   * ⚠️ 参数名必须和页面**完全一致**：
   * `workId` / `classId` / `courseId` / `workAnswerId`。
   *
   * 注意 `workId` 取页面上的 `workRelationId`，
   * `workAnswerId` 取 `workRelationAnswerId` —— 名字不一致，容易搞错。
   */
  const q = new URLSearchParams();
  q.set("workId", fields["workRelationId"] ?? fields["workId"] ?? "");
  q.set("classId", fields["classId"] ?? "");
  q.set("courseId", fields["courseId"] ?? "");
  q.set("workAnswerId", fields["workRelationAnswerId"] ?? fields["workAnswerId"] ?? "");

  const full = redoUrl + "?" + q.toString();
  try {
    // eslint-disable-next-line no-console
    console.warn(`[xxt_redo] GET ${full}`);
    const res = await fetch(full, { method: "GET", credentials: "include" });
    const raw = await res.text();
    let ok = false;
    let msg = "";
    try {
      const o = JSON.parse(raw) as { status?: number; msg?: string };
      ok = o.status === 1;
      msg = o.msg ?? "";
    } catch {
      msg = raw.slice(0, 120);
    }
    // eslint-disable-next-line no-console
    console.warn(`[xxt_redo] -> status=${ok ? 1 : 0} msg=${msg} raw=${raw.slice(0, 160)}`);
    return { ok, msg, raw };
  } catch (e) {
    return { ok: false, msg: String(e), raw: "" };
  }
}

/**
 * 提交一道题。
 *
 * @param tempSave true = 暂存（不交分、不占提交次数）；false = 正式提交
 * @param extraFields 页面级字段（enc / encWork / workRelationAnswerId / courseId / classId …）
 * @param captchaCode 验证码（服务端要求时带上重试）
 */
export async function submitQuestion(
  answerBaseUrl: string,
  fields: Record<string, string>,
  target: FillTarget,
  tempSave: boolean,
  captchaCode?: string,
): Promise<SubmitResult> {
  const body = new URLSearchParams();
  for (const [k, v] of Object.entries(fields)) {
    if (k === "answer" || k === "answers") continue; // 题号相关的我们自己填
    body.set(k, v ?? "");
  }
  applyAnswer(body, target);
  body.set(`type${target.qid}`, target.typeCode);
  // 验证码：页面上有 inputCode 字段，服务端认它
  if (captchaCode) body.set("inputCode", captchaCode);

  const url = new URL(answerBaseUrl, location.origin);
  const path = url.pathname.replace(/\/work\/phone\/doHomeWork$/, SUBMIT_PATH);
  const submitUrl = url.origin + path + "?tempSave=" + (tempSave ? "true" : "false");

  let raw = "";
  try {
    const res = await fetch(submitUrl, {
      method: "POST",
      credentials: "include",
      headers: { "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8" },
      body: body.toString(),
    });
    raw = await res.text();
  } catch (e) {
    return {
      ok: false,
      msg: `请求失败：${e instanceof Error ? e.message : String(e)}`,
      answerId: null,
      stuStatus: null,
      needCaptcha: false,
      raw: "",
    };
  }

  return parseSubmitResponse(raw);
}

/**
 * 提交**整卷**（一次请求带所有题）。
 *
 * ⚠️ **正式提交必须用这个**（实测 2026-11-04）：
 *  逐题提交时，第 1 题交分成功后**服务端会把作业锁住** → 后续题全部取不到
 *  （报「取不到该题页面」）。所以正式提交必须一次把整卷送过去。
 *
 * 关键字段：**`answerwqbid` = 所有题目 id 的逗号分隔列表**（末尾也带逗号），
 * 参考《chaoxing-samueli》的 `decode.py`：
 *   `form_data["answerwqbid"] = ",".join([q["id"] for q in questions]) + ","`
 *
 * 暂存也可以用整卷（实测 `success！`），但**逐题暂存更安全**（一题失败不影响其它题）。
 */
export async function submitPaper(
  answerBaseUrl: string,
  fields: Record<string, string>,
  targets: FillTarget[],
  tempSave: boolean,
  captchaCode?: string,
): Promise<SubmitResult> {
  const body = new URLSearchParams();
  /**
   * ⚠️⚠️ **`startsWith("type")` 会误删页面必需字段**（2026-11-15 修）。
   *
   * ## 问题
   *
   * 原来只排除「每题自己的 `type{qid}`」和「`score{qid}`」，
   * 但用了**前缀匹配**：
   * ```ts
   * if (k.startsWith("type") || k.startsWith("score")) continue;
   * ```
   * 结果把 `questionDataType`（页面 JS 里 `$("#questionDataType").val()` 要用）
   * 也一起干掉了。
   *
   * ## 现在
   *
   * 只排除**纯数字结尾**的题型/分数键（`type215435117`、`score215435117`），
   * 保留 `questionDataType` / `typeText` 这类有意义的字段。
   */
  const perQRe = /^(?:type|score)\d+$/;
  for (const [k, v] of Object.entries(fields)) {
    if (k === "answer" || k === "answers") continue;
    if (perQRe.test(k)) continue;
    body.set(k, v ?? "");
  }
  /**
   * **从答题页 URL 补齐隐藏域缺失的关键字段**（2026-12-17 加）。
   *
   * 新版测验页（`doHomeWorkNew`）把 `enc / cpi / ut / utenc` 放在 URL query 上，
   * 页面隐藏域里没有 `enc` → 提交前的 `enc blank` 校验直接拒绝（真机 21:28 实测）。
   */
  {
    const u0 = new URL(answerBaseUrl, location.origin);
    const urlKeys = ["enc", "cpi", "ut", "utenc", "courseId", "classId", "workId", "workAnswerId", "knowledgeid"];
    for (const k of urlKeys) {
      if (body.get(k)) continue;
      const v = u0.searchParams.get(k);
      if (v) body.set(k, v);
    }
  }

  const qids: string[] = [];
  for (const t of targets) {
    applyAnswer(body, t);
    body.set(`type${t.qid}`, t.typeCode);
    qids.push(t.qid);
  }
  // ★ 整卷标记
  body.set("answerwqbid", qids.join(",") + ",");
  body.set("questionId", qids[0] ?? "");
  body.set("index", "0");
  body.set("tempSave", tempSave ? "true" : "false");
  if (captchaCode) body.set("inputCode", captchaCode);
  const url = new URL(answerBaseUrl, location.origin);
  /**
   *
   * 手机版答题页 `/work/phone/doHomeWork` → `/work/phone/doNormalHomeWorkSubmit`（早就跑通）。
   * 新版网页答题页 `/work/doHomeWorkNew` 没有这个端点：原样 POST 回去只会拿到 HTML
   * （真机 20:55 / 21:18 两次 `返回不是 JSON`），它的提交走 `addStudentWorkNew`。
   */
  const endpointCandidates: string[] = [];
  if (url.pathname.includes("/work/doHomeWorkNew")) {
    endpointCandidates.push(
      "/mooc-ans/work/addStudentWorkNew",
      "/mooc-ans/work/addStudentWork",
      url.pathname,
    );
  } else {
    endpointCandidates.push(url.pathname.replace(/\/work\/phone\/doHomeWork$/, SUBMIT_PATH));
  }

  let raw = "";
  let submitUrl = url.origin + endpointCandidates[0] + "?tempSave=" + (tempSave ? "true" : "false");
  /**
   * **正式提交诊断**（2026-11-15 加）：把实际发出的 URL 和关键字段打到日志。
   */
  try {
    const keys = Array.from(body.keys());
    const important = [
      "questionDataType",
      "answerwqbid",
      "workRelationId",
      "workRelationAnswerId",
      "tempSave",
      "questionId",
      "index",
      "enc",
      "courseId",
      "classId",
    ].filter((k) => body.has(k));
    console.warn(
      `[xxt_submit] 正式提交 url=${submitUrl} total=${body.toString().length}B keys=${keys.length} ` +
        important.map((k) => `${k}=${(body.get(k) ?? "").slice(0, 28)}`).join(" | "),
    );
  } catch {
    /* ignore */
  }

  /** 逐个端点试：拿到 JSON 就停（返回 HTML = 这个端点不对）。 */
  for (const p of endpointCandidates) {
    submitUrl = url.origin + p + "?tempSave=" + (tempSave ? "true" : "false");
    try {
      const res = await fetch(submitUrl, {
        method: "POST",
        credentials: "include",
        headers: { "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8" },
        body: body.toString(),
      });
      raw = await res.text();
    } catch (e) {
      console.warn(`[xxt_submit] ${p} 请求失败：${e instanceof Error ? e.message : String(e)}`);
      continue;
    }
    if (raw.trim().startsWith("{")) break;
    console.warn(`[xxt_submit] ${p} 返回不是 JSON（${raw.length}B），换下一个端点`);
  }

  return parseSubmitResponse(raw);
}

/** 解析提交响应。 */
function parseSubmitResponse(raw: string): SubmitResult {
  let obj: { status?: boolean; msg?: string; answerId?: string | number; stuStatus?: number } = {};
  try {
    obj = JSON.parse(raw);
  } catch {
    return {
      ok: false,
      msg: "返回不是 JSON",
      answerId: null,
      stuStatus: null,
      needCaptcha: false,
      raw: raw.slice(0, 300),
    };
  }

  const msg = obj.msg ?? "";
  // 服务端要求验证码时：status 为 false，msg 里会带提示
  const needCaptcha = obj.status !== true && /验证码|verify|code/i.test(msg);
  const ok = obj.status === true;

  return {
    ok,
    msg: ok ? msg : msg || "提交失败",
    answerId: obj.answerId != null ? String(obj.answerId) : null,
    stuStatus: typeof obj.stuStatus === "number" ? obj.stuStatus : null,
    needCaptcha,
    raw: raw.slice(0, 300),
  };
}

/**
 * 把 AI 的答案文本转成页面要的编码。
 *
 * | 题型 | 页面值 |
 * |---|---|
 * | 单选 | 选项字母，如 "A" |
 * | 多选 | 字母升序拼接，如 "ABD" |
 * | 判断 | "true" / "false" |
 * | 填空 | 各空用 "|" 分隔 |
 *
 * `options` 用来把"选项文本"翻译回"选项字母"
 * （模型答的是文本，页面要的是字母）。
 *
 * ⚠️ `type` 既接受**题型码**（"0"/"1"/"2"/"3"/"4"）也接受**归一化题型**
 *    （"single"/"multiple"/"blank"/"judge"/"short"）—— 两种都兼容，
 *    免得调用方传错。
 */
export function encodeAnswer(
  type: string,
  answer: string,
  options: Array<{ value: string; label: string }>,
): string | null {
  const a = answer.trim();
  if (!a) return null;

  // 题型码 → 归一化题型
  const kind: string = (() => {
    switch (type) {
      case "0":
        return "single";
      case "1":
        return "multiple";
      case "2":
        return "blank";
      case "3":
        return "judge";
      case "4":
        return "short";
      default:
        return type;
    }
  })();

  switch (kind) {
    case "single":
    case "multiple": {
      /**
       * ⚠️ **模型可能给"选项文本"，也可能直接给"选项字母"**（实测 GLM 两种都出现过：
       *    单选给 "C"、多选给 "A,B,D"）。
       *
       * 所以每个片段要**两条路都试**：
       *   1. 当作**文本**去匹配选项 → 拿到字母；
       *   2. 当作**字母**本身（且确实存在这个选项）→ 直接用。
       * 两条都不中 → 认不出 → 返回 null（宁可留人工，也不写错）。
       */
      const parts = a.split(/[、,，\s]+/).filter((s) => s.trim().length > 0);
      const letters: string[] = [];
      for (const p of parts) {
        const t = p.trim();
        // 1) 按文本匹配
        const byText = options.find((o) => o.label.trim() === t);
        if (byText) {
          letters.push(byText.value);
          continue;
        }
        // 2) 当作字母（模型直接给字母的情况）
        const byValue = options.find((o) => o.value === t);
        if (byValue) {
          letters.push(byValue.value);
          continue;
        }
        // 3) 字母大小写不一致（如模型给 "c"）
        const byValueCi = options.find((o) => o.value.toLowerCase() === t.toLowerCase());
        if (byValueCi) {
          letters.push(byValueCi.value);
          continue;
        }
        /**
         * ⚠️ **保底：模型给了合法字母但 DOM 里找不到该选项**（2026-11-15 加）。
         *
         * ## 实测场景
         *
         * 图片题（题干+选项都在图里）：DOM 里可能只有 `<label>A.</label>`、
         * `<label>B.</label>` 这种**残缺占位**，实际选项是 A~F 六个。
         * 视觉模型正确读出了 "F"，但 `options` 里只有 A/B → 匹配失败。
         *
         * 之前这里 `return null`（宁可留人工也不猜），结果这些题全被跳过：
         * ```
         * 第 1 题：答案编码不了（题型码=0 值="F"），这题留给你自己做
         * 提交完成：13/16 题成功
         * ```
         *
         * ## 现在
         *
         * 只要模型给的是**合法单选字母**（A~H、单个字符），就直接用它 ——
         * 学习通提交时按字母写值，不需要 DOM 里有对应元素。
         *
         * ⚠️ 仍然守铁律：**不猜**。只接受单个 A-H 字母，别的一律返回 null。
         */
        if (/^[A-Ha-h]$/.test(t)) {
          letters.push(t.toUpperCase());
          continue;
        }
        return null; // 认不出就不写
      }
      if (letters.length === 0) return null;
      if (kind === "single") {
        // 单选只能一个
        return letters.length === 1 ? letters[0] ?? null : null;
      }
      // 多选：至少 2 个才合理；字母升序去重拼接（页面自己的 sortMultiAnswer 也是这个规则）
      if (letters.length < 2) return null;
      return [...new Set(letters)].sort().join("");
    }

    case "judge": {
      if (a === "对" || a === "错") return a === "对" ? "true" : "false";
      const lower = a.toLowerCase();
      if (lower === "true" || lower === "false") return lower;
      return null;
    }

    case "blank":
      // 填空：各空用 | 分隔（原样）
      return a;

    default:
      // 简答/论述等文本题：交给 UEditor 写（那是另一条路）
      return null;
  }
}
