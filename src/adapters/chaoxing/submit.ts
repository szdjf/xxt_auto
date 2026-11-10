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
  for (const [k, v] of Object.entries(fields)) {
    if (k === "answer" || k === "answers") continue;
    if (k.startsWith("type") || k.startsWith("score")) continue;
    body.set(k, v ?? "");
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
