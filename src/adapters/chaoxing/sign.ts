/**
 * 学习通签到 adapter（本地内嵌版）。
 *
 * 设计目标（对应「把远程下发 JS 搬到客户端」的诉求）：
 *  - 零服务器依赖：所有接口地址、参数、类型判定全部写死在本文件，不向任何第三方
 *    脚本托管点拉取代码（对比小北云：从 xbyjsscript.bfmzdx.cn 拉 JS 再 evalJS）。
 *  - 复用页面登录态：不读 vc3（HttpOnly，JS 拿不到），用携带凭证的请求让浏览器
 *    自动带上完整 Cookie（含 vc3 / _uid / fid）。
 *  - 类型化：按超星 otherId 分派 6 种签到，坐标 / enc / 签到码由调用方显式给出，
 *    本模块只负责"构造请求 + 解析回执"，不替调用方决定填什么。
 *
 * 协议出处（2026-11 实测）：lihe-he/xuexitong docs/protocol.md、HEDBS/chaoxing-sign、
 * TFboy1/xxtSignApi。所有 URL 集中在本文件顶部，接口变更只改这里。
 *
 * ⚠️ 边界：本模块只做"读到进行中的签到"和"提交一次签到请求"，不做后台常驻监听、
 *    不做多账号、不做人脸/滑块验证码破解。这些都需要额外的风控对抗，超出范围。
 */

// ── 接口地址（集中在此，便于接口变更时单点修改） ──────────────────
const EP = {
  /** 课程列表：返回 JSON，content.id=classId，course.data[].id=courseId */
  COURSE_LIST: "https://mooc1-api.chaoxing.com/mycourse/backclazzdata?view=json&rss=1",
  /** 活动列表：activeList[]，status==1 且 0<=otherId<=5 为进行中的签到 */
  ACTIVE_LIST: "https://mobilelearn.chaoxing.com/v2/apis/active/student/activelist",
  /** 活动详情：判定 otherId / ifphoto / activeSort / 起止时间 */
  ACTIVE_INFO: "https://mobilelearn.chaoxing.com/v2/apis/active/getPPTActiveInfo",
  /** 预签到链第 1 步 */
  PRE_SIGN: "https://mobilelearn.chaoxing.com/newsign/preSign",
  /** 反作弊链第 2 步：从返回的 JS 里抠 code */
  ANALYSIS: "https://mobilelearn.chaoxing.com/pptSign/analysis",
  /** 反作弊链第 3 步 */
  ANALYSIS2: "https://mobilelearn.chaoxing.com/pptSign/analysis2",
  /** 提交签到（GET，返回纯文本） */
  STU_SIGN: "https://mobilelearn.chaoxing.com/pptSign/stuSignajax",
  /** 真实姓名（签到 name 参数） */
  ACCOUNT: "https://passport2.chaoxing.com/mooc/accountManage",
} as const;

/** 签到类型：与超星 otherId 对齐，另加拍照（otherId=0 且 ifphoto=1）。 */
export type SignType =
  | "general"   // 普通签到
  | "qrcode"    // 二维码签到
  | "gesture"   // 手势签到
  | "location"  // 位置签到
  | "code"      // 签到码签到
  | "photo"     // 拍照签到
  | "unknown";

export interface SignActivity {
  /** 活动 ID */
  activeId: string;
  /** 课程 ID */
  courseId: string;
  /** 班级 ID */
  classId: string;
  /** 活动名称（如"签到"） */
  name: string;
  /** 签到类型 */
  type: SignType;
  /** 毫秒时间戳 */
  startTime: number;
  endTime: number;
  /** 详情里的原始 otherId，便于诊断 */
  otherId: number;
  /** 详情里的 ifphoto */
  ifphoto: number;
  /** activeSort，otherId 未命中时的兜底判型 */
  activeSort: number;
}

export interface CourseRef {
  courseId: string;
  classId: string;
  name: string;
}

/**
 * 提交参数。只有对应签到类型需要的字段才必须给：
 *  - location: latitude / longitude（BD-09 百度坐标）+ address
 *  - qrcode:   enc（扫码文本或纯 enc 均可，内部会自动抠）
 *  - code:     signCode
 *  - photo:    objectId（先传到超星云盘拿到的文件 ID）
 *  - general/gesture: 无需额外字段
 */
export interface SignSubmitParams {
  name?: string;
  latitude?: string;
  longitude?: string;
  address?: string;
  enc?: string;
  signCode?: string;
  objectId?: string;
  /** 位置签到是否提交（ifTiJiao=1 才会落库） */
  ifTiJiao?: boolean;
}

export interface SignResult {
  ok: boolean;
  /** 服务端原始回执（success / fail / 距离签到位置 N 米 / ...） */
  raw: string;
  /** 人类可读的解释 */
  message: string;
  /** 走完整条链的诊断信息 */
  trace: string[];
}

// ── 可注入的请求函数（便于 Node 单测；浏览器默认用携带凭证的 fetch） ──
export type FetchLike = (url: string, init?: RequestInit) => Promise<{ ok: boolean; status: number; text: () => Promise<string>; url: string }>;

/**
 * 默认请求：优先用油猴的 GM_xmlhttpRequest（配合 @connect *.chaoxing.com 可跨子域、
 * 且自动带 HttpOnly cookie，包括 vc3）。没有油猴环境（如 Android WebView 壳）时
 * 退回 fetch(credentials:include)——此时脚本应运行在 mobilelearn.chaoxing.com 域的
 * 签到页上，请求同源，同样带全 cookie。
 *
 * 为什么优先 GM_xhr：从 mooc1/i.mooc 页 fetch 到 mobilelearn 属跨子域，可能触发 CORS；
 * GM_xhr 不受同源策略限制，是油猴下最稳的通道。
 */
type Gmxhr = (detail: {
  method: string;
  url: string;
  headers?: Record<string, string>;
  timeout?: number;
  onload: (r: { status: number; responseText: string; finalUrl?: string }) => void;
  onerror: (r: { status?: number; responseText?: string }) => void;
}) => unknown;

function detectGmxhr(): Gmxhr | null {
  const g = (globalThis as unknown as { GM_xmlhttpRequest?: Gmxhr }).GM_xmlhttpRequest;
  return typeof g === "function" ? g : null;
}

const defaultFetch: FetchLike = (url, init) => {
  const gmx = detectGmxhr();
  if (gmx) {
    return new Promise((resolve, reject) => {
      gmx({
        method: init?.method ?? "GET",
        url,
        timeout: 15000,
        headers: { Referer: location.href },
        onload: (r) => resolve({
          ok: r.status >= 200 && r.status < 400,
          status: r.status,
          url: r.finalUrl ?? url,
          text: async () => r.responseText,
        }),
        onerror: (r) => reject(new Error(`GM_xmlhttpRequest error status=${r?.status ?? "?"}`)),
      });
    });
  }
  return fetch(url, { credentials: "include", ...init }) as unknown as ReturnType<FetchLike>;
};

/** 从 document.cookie 读一个值；读不到返回空串（vc3 读不到是正常的）。 */
export function readCookie(name: string): string {
  if (typeof document === "undefined") return "";
  const parts = document.cookie ? document.cookie.split(";") : [];
  for (const p of parts) {
    const i = p.indexOf("=");
    if (i < 0) continue;
    if (p.slice(0, i).trim() === name) return decodeURIComponent(p.slice(i + 1).trim());
  }
  return "";
}

/** 当前登录用户 uid（Cookie 里的 _uid）。 */
export function currentUid(): string {
  return readCookie("_uid");
}

/** 学校 ID（Cookie 里的 fid）。 */
export function currentFid(): string {
  return readCookie("fid") || "0";
}

/** 从扫码得到的文本里抠出 enc：支持纯 enc、SIGNIN: 前缀、完整 URL。 */
export function extractEnc(input: string): string {
  const s = (input || "").trim();
  if (!s) return "";
  // 完整 URL：取 enc 查询参数（注意 enc 可能带 %2B 等编码）
  const m = s.match(/[?&]enc=([^&]+)/i);
  if (m?.[1]) {
    try { return decodeURIComponent(m[1]); } catch { return m[1]; }
  }
  // SIGNIN:前缀 或 末尾 &enc=xxx
  const m2 = s.match(/enc[=:]?\s*([0-9A-Za-z]{16,})/i);
  if (m2?.[1]) return m2[1];
  // 纯 enc：一串较长的字母数字
  if (/^[0-9A-Za-z]{16,}$/.test(s)) return s;
  return "";
}

/** 按 otherId / ifphoto / activeSort 判定签到类型。 */
export function classifySign(otherId: number, ifphoto: number, activeSort: number): SignType {
  if (otherId === 0) return ifphoto === 1 ? "photo" : "general";
  if (otherId === 2) return "qrcode";
  if (otherId === 3) return "gesture";
  if (otherId === 4) return "location";
  if (otherId === 5) return "code";
  // otherId 未命中时退回 activeSort
  if (activeSort === 5) return "photo";
  if (activeSort === 6 || activeSort === 7 || activeSort === 8) return "qrcode";
  if (activeSort === 9) return "code";
  return "unknown";
}

function qs(obj: Record<string, string | number>): string {
  const u = new URLSearchParams();
  for (const [k, v] of Object.entries(obj)) u.set(k, String(v));
  return u.toString();
}

/** 判定"未登录"回执：不同接口表现不同，统一在这里识别。 */
function looksLoggedOut(text: string, finalUrl: string): boolean {
  if (/passport2\.chaoxing\.com\/(mlogin|wlogin|login)/.test(finalUrl)) return true;
  if (/widget\/mobileError/.test(finalUrl)) return true;
  if (/请先登录|用户未登录|未登陆|未登录或其他|你没有权限/.test(text)) return true;
  return false;
}

/** 解析"距离签到位置 N 米"里的 N，用于坐标校正。 */
export function parseDistanceMeter(raw: string): number | null {
  const m = raw.match(/距离签到位置\s*(\d+)\s*米/);
  return m ? Number(m[1]) : null;
}

/** 给坐标加一个可配置的小抖动，避免与全班提交完全相同的点（默认关闭）。 */
export function jitterCoord(lat: string, lng: string, meters = 8): { lat: string; lng: string } {
  const a = Number(lat);
  const b = Number(lng);
  if (!Number.isFinite(a) || !Number.isFinite(b)) return { lat, lng };
  // 1 纬度 ≈ 111320 米；经度按纬度缩放
  const dLat = (Math.random() - 0.5) * 2 * meters / 111320;
  const dLng = (Math.random() - 0.5) * 2 * meters / (111320 * Math.cos(a * Math.PI / 180));
  return {
    lat: (a + dLat).toFixed(7),
    lng: (b + dLng).toFixed(7),
  };
}

/**
 * 签到客户端：把请求函数注入进来，便于单测替换。
 */
export class SignClient {
  private f: FetchLike;

  constructor(fetchImpl: FetchLike = defaultFetch) {
    this.f = fetchImpl;
  }

  /** GET 一个接口并把响应文本取回，同时记录是否被重定向到登录页。 */
  private async get(url: string): Promise<{ text: string; finalUrl: string }> {
    const res = await this.f(url, { method: "GET" });
    return { text: await res.text(), finalUrl: res.url || url };
  }

  /** 拉课程列表。返回 courseId / classId 对。 */
  async listCourses(): Promise<CourseRef[]> {
    const { text, finalUrl } = await this.get(EP.COURSE_LIST);
    if (looksLoggedOut(text, finalUrl)) throw new Error("未登录：课程列表跳到了登录页");
    // 兼容 JSON：channelList[].content.id=classId，course.data[].id=courseId
    try {
      const data = JSON.parse(text);
      const out: CourseRef[] = [];
      const channels = data?.channelList ?? [];
      for (const ch of channels) {
        const classId = String(ch?.content?.id ?? "");
        const courses = ch?.course?.data ?? [];
        for (const c of courses) {
          const courseId = String(c?.id ?? "");
          if (courseId && classId) {
            out.push({ courseId, classId, name: String(c?.name ?? "") });
          }
        }
      }
      return out;
    } catch {
      // 兜底：HTML 里按块抽 courseId / clazzId（避免跨块错配）
      const out: CourseRef[] = [];
      const blocks = text.split(/<div class="course clearfix/).slice(1);
      for (const b of blocks) {
        const cid = (b.match(/name="courseId"\s+value="(\d+)"/) || [])[1];
        const clazz = (b.match(/name="clazzId"\s+value="(\d+)"/) || [])[1];
        const name = (b.match(/title="([^"]+)"/) || [])[1] ?? "";
        if (cid && clazz) out.push({ courseId: cid, classId: clazz, name });
      }
      return out;
    }
  }

  /** 拉某门课的活动列表，筛出"进行中"的签到活动。 */
  async listActivities(course: CourseRef): Promise<SignActivity[]> {
    const url = EP.ACTIVE_LIST + "?" + qs({
      fid: course.classId,
      courseId: course.courseId,
      classId: course.classId,
      showNotStartedActive: 0,
      _: Date.now(),
    });
    const { text, finalUrl } = await this.get(url);
    if (looksLoggedOut(text, finalUrl)) throw new Error("未登录：活动列表跳到了登录页");
    let json: unknown;
    try { json = JSON.parse(text); } catch { return []; }
    const data = (json as { data?: { activeList?: unknown[] } })?.data;
    // data==null 通常是限流，不是"没有签到"
    if (!data || !Array.isArray(data.activeList)) return [];
    const out: SignActivity[] = [];
    for (const a of data.activeList as Array<Record<string, unknown>>) {
      const otherId = Number(a.otherId ?? -1);
      const status = Number(a.status ?? 0);
      if (status !== 1 || otherId < 0 || otherId > 5) continue;
      out.push({
        activeId: String(a.id ?? ""),
        courseId: course.courseId,
        classId: course.classId,
        name: String(a.nameOne ?? "签到"),
        type: classifySign(otherId, Number(a.ifphoto ?? 0), Number(a.activeSort ?? 0)),
        startTime: Number(a.startTime ?? 0),
        endTime: Number(a.endTime ?? 0),
        otherId,
        ifphoto: Number(a.ifphoto ?? 0),
        activeSort: Number(a.activeSort ?? 0),
      });
    }
    return out;
  }

  /** 拉活动详情，重新判定类型（列表页信息可能不全）。 */
  async getActivityInfo(activeId: string): Promise<SignActivity | null> {
    const { text, finalUrl } = await this.get(EP.ACTIVE_INFO + "?" + qs({ activeId }));
    if (looksLoggedOut(text, finalUrl)) throw new Error("未登录：活动详情返回未登录");
    let json: unknown;
    try { json = JSON.parse(text); } catch { return null; }
    const d = (json as { result?: number; data?: Record<string, unknown> })?.data;
    if (!d) return null;
    const otherId = Number(d.otherId ?? -1);
    return {
      activeId,
      courseId: String(d.courseId ?? ""),
      classId: String(d.classId ?? ""),
      name: String(d.nameOne ?? "签到"),
      type: classifySign(otherId, Number(d.ifphoto ?? 0), Number(d.activeSort ?? 0)),
      startTime: Number(d.startTime ?? 0),
      endTime: Number(d.endTime ?? 0),
      otherId,
      ifphoto: Number(d.ifphoto ?? 0),
      activeSort: Number(d.activeSort ?? 0),
    };
  }

  /** 取真实姓名；失败返回空串（name 为空时服务端也可能接受）。 */
  async whoami(): Promise<string> {
    const { text } = await this.get(EP.ACCOUNT);
    // 实测结构：<p class="fr colorBlue">张三</p>姓名
    const pats = [
      /<p[^>]*class="[^"]*colorBlue[^"]*"[^>]*>\s*([^<]+?)\s*<\/p>\s*姓名/,
      /<p[^>]*class="[^"]*color999[^"]*"[^>]*>\s*([^<]+?)（已认证）/,
      /id="messageName"\s+value="([^"]+)"/,
    ];
    for (const re of pats) {
      const m = text.match(re);
      if (m?.[1]?.trim()) return m[1].trim();
    }
    return "";
  }

  /**
   * 反作弊链：preSign → analysis → analysis2。
   * 协议的"不能跳"步骤：跳过会导致部分活动提交失败。
   */
  async runPreChain(activeId: string, courseId: string, classId: string, uid: string, trace: string[]): Promise<void> {
    const pre = EP.PRE_SIGN + "?" + qs({
      courseId,
      classId,
      activePrimaryId: activeId,
      general: 1,
      sys: 1,
      ls: 1,
      appType: 15,
      tid: "",
      uid,
      ut: "s",
    });
    const r1 = await this.get(pre);
    trace.push(`preSign: ${r1.text.slice(0, 40).replace(/\s+/g, " ")}`);
    if (looksLoggedOut(r1.text, r1.finalUrl)) throw new Error("未登录：preSign 要求登录");

    // analysis：从返回的 JS 里抠 32 位 code
    const r2 = await this.get(EP.ANALYSIS + "?" + qs({ vs: 1, DB_STRATEGY: "RANDOM", aid: activeId }));
    const codeMatch = r2.text.match(/code\s*=\s*'\+?\s*([0-9A-Za-z]+)'/);
    if (codeMatch && codeMatch[1]) {
      const r3 = await this.get(EP.ANALYSIS2 + "?" + qs({ DB_STRATEGY: "RANDOM", code: codeMatch[1] }));
      trace.push(`analysis2: ${r3.text.slice(0, 40).replace(/\s+/g, " ")}`);
    } else {
      trace.push("analysis: 未发现 code，跳过 analysis2（部分活动不需要）");
    }
    // 协议要求约 500ms 间隔
    await new Promise((r) => setTimeout(r, 500));
  }

  /**
   * 构造提交 URL。按类型拼参数——这是"本地内嵌"的核心：
   * 小北云由远程 JS 拼，这里直接在本地拼。
   */
  buildSubmitUrl(act: SignActivity, p: SignSubmitParams, uid: string, fid: string): string {
    const base: Record<string, string | number> = {
      activeId: act.activeId,
      uid,
      fid: fid || "0",
      courseId: act.courseId,
      classId: act.classId,
      name: p.name ?? "",
      clientip: "",
      appType: 15,
    };
    switch (act.type) {
      case "general":
      case "gesture":
        base.latitude = -1;
        base.longitude = -1;
        break;
      case "code":
        base.latitude = -1;
        base.longitude = -1;
        base.signCode = p.signCode ?? "";
        break;
      case "location":
        base.address = p.address ?? "";
        base.latitude = p.latitude ?? "";
        base.longitude = p.longitude ?? "";
        base.ifTiJiao = p.ifTiJiao === false ? 0 : 1;
        // 位置签到协议里 fid 用 0 也可
        break;
      case "photo":
        base.objectId = p.objectId ?? "";
        base.latitude = -1;
        base.longitude = -1;
        break;
      case "qrcode": {
        base.enc = extractEnc(p.enc ?? "");
        if (p.latitude && p.longitude) {
          base.location = JSON.stringify({
            result: "1",
            address: p.address ?? "",
            latitude: Number(p.latitude),
            longitude: Number(p.longitude),
            altitude: 100,
          });
        }
        break;
      }
      default:
        break;
    }
    return EP.STU_SIGN + "?" + qs(base);
  }

  /** 解释服务端纯文本回执。 */
  interpret(raw: string, act: SignActivity): SignResult {
    const t = raw.trim();
    const ok = /^success2?$/.test(t);
    let message: string;
    if (ok) message = `签到成功（${act.type}）`;
    else if (/已经签到过/.test(t)) message = "已签到过，无需重复提交";
    else if (/需要二维码|fail-need-qrcode/.test(t)) message = "需要二维码 enc（请提供老师屏幕上的二维码）";
    else if (extractEnc(t) || /重新扫描/.test(t)) message = "二维码 enc 失效，请重新扫码";
    else if (/validate/.test(t)) message = "触发滑块验证，本次未签到";
    else if (parseDistanceMeter(t) !== null) message = `位置超范围：${parseDistanceMeter(t)} 米，请校正坐标`;
    else if (/请先登录|用户未登录|未登陆/.test(t)) message = "登录态失效，请重新登录学习通";
    else if (/fail/.test(t)) message = "签到失败（服务端返回 fail）";
    else message = `服务端回执：${t || "(空)"}`;
    return { ok, raw: t, message, trace: [] };
  }

  /**
   * 完整签一次：预检链 → 提交 → 解释回执。
   */
  async sign(act: SignActivity, params: SignSubmitParams, trace: string[] = []): Promise<SignResult> {
    const uid = currentUid();
    const fid = currentFid();
    if (!uid) {
      return { ok: false, raw: "", message: "读不到 _uid Cookie，请确认已登录学习通", trace };
    }
    try {
      // 详情重判类型（列表页给的 otherId 可能粗略）
      const info = await this.getActivityInfo(act.activeId);
      const effective = info ?? act;
      trace.push(`活动类型：${effective.type}（otherId=${effective.otherId}, ifphoto=${effective.ifphoto}）`);

      await this.runPreChain(effective.activeId, effective.courseId || act.courseId, effective.classId || act.classId, uid, trace);

      const url = this.buildSubmitUrl(effective, params, uid, fid);
      trace.push(`提交：${url.replace(uid, "<uid>")}`);
      const res = await this.f(url, { method: "GET" });
      const raw = await res.text();
      const result = this.interpret(raw, effective);
      result.trace = trace;
      return result;
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      return { ok: false, raw: "", message: `异常：${msg}`, trace };
    }
  }

  /** 列出所有课程里"进行中"的签到（顺序遍历，避免限流）。 */
  async listAllSignins(): Promise<{ activities: SignActivity[]; trace: string[] }> {
    const trace: string[] = [];
    const courses = await this.listCourses();
    trace.push(`课程数：${courses.length}`);
    const all: SignActivity[] = [];
    for (const c of courses) {
      try {
        const acts = await this.listActivities(c);
        if (acts.length) {
          trace.push(`${c.name || c.courseId}: ${acts.length} 个进行中签到`);
          all.push(...acts);
        }
      } catch (e) {
        trace.push(`${c.name || c.courseId}: 跳过（${e instanceof Error ? e.message : String(e)}）`);
      }
    }
    return { activities: all, trace };
  }
}
