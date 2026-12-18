/**
 * 刷课（adapter 层）。
 *
 * 机制（全部 2026-11-04 真机实测，见《开发文档》§18.12）：
 *
 *   ① 课程列表：POST /mooc2-ans/visit/courselistdata
 *      body: courseType=1&courseFolderId=0&query=&superstarClass=0
 *      → HTML 里 div.course，每个含 input.courseId / input.clazzId / a[href] 里的 cpi
 *
 *   ② 章节树：GET /mooc2-ans/mycourse/studentcourse?courseid=&clazzid=&cpi=&ut=s
 *      → HTML 里 div.chapter_item#cur{chapterId}（onclick 是 toOld(courseId, chapterId, clazzId, enc)）
 *      → 页面里的 #enc 是**课程级**的章节验证码令牌
 *
 *   ③ 章节验证码：GET /mooc-ans/verifyCode/studychapter  （图片，人工输入）
 *      → 填进 #identifyCodeRandom，点「开始学习」
 *      → 页面调 getTeacherAjax(..., chapterVerCode, ...) 拿任务卡片
 *
 *   ④ 任务卡片：GET /mooc-ans/mycourse/studentstudyAjax
 *      ?courseId=&clazzid=&chapterId=&cpi=&verificationcode=&mooc2=1
 *      &toComputer=&microTopicId=0&editorPreview=0&isPreviewVideo=false
 *      &videoWidth=0&videoHeight=0&targetVideoJobId=&cardIndex=0
 *
 * ⚠️ **铁律 5：只做"页面内等价于人工点击"的操作。**
 *    不伪造 /multimedia/log 等进度上报 —— 播放器的进度由页面自己按真实播放时长上报。
 *    （参考《木金网课助手》百万安装量的做法：它也是只设倍速，不伪造上报。）
 *
 * ⚠️ **解析用纯字符串，不用 DOMParser** —— 这样在 Node 里也能单测（DOMParser 只有浏览器有），
 *    而且比建 DOM 快得多。
 */

export interface CourseItem {
  courseId: string;
  clazzId: string;
  cpi: string;
  title: string;
  /**
   * **课程的真实入口 URL**（2026-11-06 加）。
   *
   * ⚠️ 这是解决「参数验证不通过」的关键。
   *
   * 原来只用 courseId/clazzId 拼 `/mycourse/stu?cpi=&enc=`，
   * 但 `cpi` 和 `enc` 从框架页取的都是**错的值**（实测所有课 cpi 都是同一个
   * 414308353，enc 也对不上），服务端直接返回 `<p>参数验证不通过</p>`（783 字节）。
   *
   * 而课程列表里每门课的 `<a href>` **自带正确的参数** ——
   * 直接用这个 URL 请求就能拿到章节。
   */
  href: string;
  /**
   * **学期标签**（2026-11-12 加，课程按学期分组用）。
   *
   * 从课程卡片块里抓 `20XX-20XX-?`（如 `2026-2027-1`）或 `20XX-20XX`；
   * 抓不到就空串（UI 归到「未分学期」组）。
   */
  term: string;
  /** 该课程在列表页的原始 HTML（诊断用：看列表页到底有没有 enc）。 */
  raw: string;
}

export interface ChapterItem {
  /** 章节 id（#cur{chapterId}）。 */
  chapterId: string;
  /** 章节标题，如「第一课时」。 */
  title: string;
  /** 章节层级序号，如 "1.1"。 */
  index: string;
  /** 所属单元名。 */
  unit: string;
  /**
   * **该章节是否已完成**（2026-11-28 真机核实后加）。
   *
   * 真机章节树两种标记：
   *  - 已完成：`<div class="catalog_state icon_yiwanc …"><span class="bntHoverTips">已完成</span></div>`
   *  - 未完成：`<div class="catalog_jindu …"><span class="catalog_points_yi">1</span><span class="bntHoverTips">N个待完成任务点</span></div>`
   */
  finished: boolean;
}

/** 从一个章节块 HTML/DOM 判定是否已完成（见 ChapterItem.finished 说明）。 */
function chapterFinished(block: string): boolean {
  if (/icon_yiwanc/i.test(block)) return true;
  const tip = (/<span class="bntHoverTips">([^<]*)<\/span>/i.exec(block)?.[1] ?? "").trim();
  if (tip === "已完成") return true;
  /**
   * 新版章节行（2026-12-16 实测）：
   *   `<span class="catalog_points_yi">1</span><span class="bntHoverTips">1个待完成任务点</span>`
   * 数字是「待完成任务点」个数 —— 为 0 说明这一章的任务点全过了。
   * （1.5 视频 isPassed=true 但章节行仍显示 1 个待完成，所以这个判定要配合
   *   `icon_yiwanc` / tip=已完成 一起用，单看 pending=0 只在数据刷新后出现。）
   */
  const pend = /class=["'][^"']*catalog_points_yi[^"']*["'][^>]*>\s*(\d+)\s*</i.exec(block);
  if (pend && Number(pend[1]) === 0) return true;
  return false;
}

/**
 * 章节页头部的「已完成任务点: 10/26」总进度（2026-12-16 加）。
 *
 * 实测 `<h2 class="xs_head_name"> <i ...></i> 已完成任务点: <span style="color:#00B368">10</span>/26 ...`。
 * 这是服务端真正记账的任务点数 —— 章节级 finished 要等整章任务点全过才亮，
 * 只按章节数算进度会长时间显示 0%，用户以为没刷上。
 */
export function parsePointsProgress(html: string): { done: number; total: number } {
  const m =
    /已完成任务点[：:]\s*(?:<[^>]+>\s*)*(\d+)\s*<\/span>\s*\/\s*(\d+)/i.exec(html) ??
    /已完成任务点[：:]\s*(\d+)\s*\/\s*(\d+)/i.exec(html);
  if (!m) return { done: 0, total: 0 };
  return { done: Number(m[1]) || 0, total: Number(m[2]) || 0 };
}

export interface ShuakeTask {
  /** 任务 id（otherInfo 里解析）。 */
  jobId: string;
  /** 任务类型：VIDEO / Document / Work / Audio … */
  type: string;
  /** 任务标题。 */
  title: string;
  /** 视频时长（秒），页面有就填。 */
  duration: number | null;
  /** 是否已完成。 */
  finished: boolean;
  /** 视频地址（用于直接开播放器）。 */
  url: string | null;
  /** 原始 otherInfo（部分信息只能从这里取）。 */
  raw: string;
}

/** 倍速档位（与《木金网课助手》一致，实测其倍速列表）。 */
export const SPEED_OPTIONS: readonly number[] = [
  1, 1.25, 1.5, 1.75, 2, 2.25, 2.5, 2.75, 3, 3.5, 4, 6, 8, 16,
];

export const DEFAULT_SPEED = 16;

// ── 小工具 ────────────────────────────────────────────────

/** HTML 实体反转义（只处理常见的几个，够用）。 */
function decodeEntities(s: string): string {
  return s
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&nbsp;/g, " ")
    .replace(/&amp;/g, "&");
}

/** 去掉标签，留下文本。 */
function stripTags(s: string): string {
  return decodeEntities(s.replace(/<[^>]*>/g, " ")).replace(/\s+/g, " ").trim();
}

/** 在一段 HTML 里取某个 id 的 input 的 value。 */
function inputValueById(html: string, id: string): string | null {
  const re = new RegExp(`<input[^>]*\\bid="${id}"[^>]*>`, "i");
  const tag = re.exec(html)?.[0];
  if (!tag) return null;
  const v = /value="([^"]*)"/.exec(tag)?.[1];
  return v !== undefined ? decodeEntities(v) : null;
}

/** 在一段 HTML 里取某个 class 的元素的 value。 */
function inputValueByClass(html: string, cls: string): string | null {
  const re = new RegExp(`<input[^>]*\\bclass="[^"]*\\b${cls}\\b[^"]*"[^>]*>`, "i");
  const tag = re.exec(html)?.[0];
  if (!tag) return null;
  const v = /value="([^"]*)"/.exec(tag)?.[1];
  return v !== undefined ? decodeEntities(v) : null;
}

// ── 课程列表 ──────────────────────────────────────────────

/**
 * 解析课程列表 HTML。
 *
 * 每个课程是一个 `<div class="course clearfix learnCourse stu_xxx">` 块，里面有
 * `input.courseId` / `input.clazzId` / `a[href]`（含 cpi）/ `span.course-name overHidden2`（title）。
 *
 * ⚠️ 两个坑：
 *  1. 页面里还有 `div.course-list` / `div.course-info` / `div.course-cover` ——
 *     分块时必须**只认 class 以 "course " 开头或恰好是 "course"** 的块，
 *     否则会把整个列表当成一个课程。
 *  2. 课程名在 `span.course-name overHidden2` 的 **title 属性**里，
 *     且含 `&nbsp;`（要转成空格）。
 */
export function parseCourseList(html: string): CourseItem[] {
  const out: CourseItem[] = [];
  // class 恰好是 course，或以 "course " 开头（后跟 clearfix learnCourse stu_xxx）
  const re = /<div[^>]*class="course(?:\s[^"]*)?"[\s\S]*?(?=<div[^>]*class="course(?:\s|")|<\/body>)/gi;
  for (const m of html.matchAll(re)) {
    const block = m[0];
    const courseId = inputValueByClass(block, "courseId") ?? "";
    const clazzId = inputValueByClass(block, "clazzId") ?? "";
    if (!courseId || !clazzId) continue;
    const href = /<a[^>]*href="([^"]*)"/i.exec(block)?.[1] ?? "";
    /**
     * **cpi 多来源探测**（2026-11-05 修「所有课都拉不到章节」）。
     *
     * 原来只从 `a[href]` 的 `cpi=` 参数取。但**新版学习通的列表 href 不带 cpi 了**，
     * 于是 cpi 永远是空串 → 拉章节请求带空 cpi → 服务端返回空章节树 →
     * 用户看到"所有课都没有刷课任务"。
     *
     * 现在按优先级依次尝试：
     *  1. `a[href]` 的 `?cpi=`（老版页面）
     *  2. `<input id="cpi" value="…">` 或 `name="cpi"`
     *  3. `data-cpi="…"` 属性
     *  4. JS 变量 `cpi = "…"`
     *
     * 都取不到就返回空（调用方会在拉章节前再从课程主页补探一次）。
     */
    let cpi = /[?&]cpi=([^&"]+)/.exec(decodeEntities(href))?.[1] ?? "";
    if (!cpi) {
      // ② <input id="cpi" value="…"> / <input name="cpi" value="…">
      const im =
        /<input[^>]*\b(?:id|name)=["']cpi["'][^>]*\bvalue=["']([^"']+)["']/i.exec(block) ??
        /<input[^>]*\bvalue=["']([^"']+)["'][^>]*\b(?:id|name)=["']cpi["']/i.exec(block);
      cpi = im?.[1] ?? "";
    }
    if (!cpi) {
      // ③ data-cpi="…"
      cpi = /data-cpi=["']([^"']+)["']/i.exec(block)?.[1] ?? "";
    }
    if (!cpi) {
      // ④ JS 变量
      cpi = /(?:^|[^a-zA-Z_$])cpi\s*[:=]\s*["'](\d+)["']/i.exec(block)?.[1] ?? "";
    }

    // 课程名：找 class 里带 course-name 的 span，取它的 title（没有就用文本）
    let title = "";
    const spanRe = /<span([^>]*)>([\s\S]*?)<\/span>/gi;
    for (const s of block.matchAll(spanRe)) {
      const attrs = s[1] ?? "";
      if (!/class="[^"]*course-name/.test(attrs)) continue;
      title = /title="([^"]*)"/.exec(attrs)?.[1] ?? stripTags(s[2] ?? "");
      break;
    }
    if (!title) {
      title = stripTags(block.replace(/<input[^>]*>/gi, "")).slice(0, 40);
    }

    out.push({
      courseId,
      clazzId,
      cpi: decodeEntities(cpi),
      title: decodeEntities(title).replace(/ /g, " ").trim(),
      /**
       * 课程的真实入口 URL（**关键**）。
       *
       * 实测：只有这个 href 带齐了正确的 cpi + enc，
       * 用它请求才能拿到章节；自己拼参数会被服务端拒绝
       * （返回 783 字节的「参数验证不通过」）。
       */
      href: decodeEntities(href).trim(),
      /**
       * **学期标签**（2026-11-12 加）。
       * 课程卡片里的 `20XX-20XX-?`（学年学期）优先，退而求其次取第一个 `20XX` 年份；
       * 都没有 → 空串。
       */
      term: (() => {
        const text = decodeEntities(block);
        return /20\d{2}-20\d{2}(?:-\d)?/.exec(text)?.[0] ?? /20\d{2}/.exec(text)?.[0] ?? "";
      })(),
      /** 列表页原始块（诊断用：看有没有 enc 之类的隐藏参数）。 */
      raw: block,
    });
  }
  return out;
}

// ── 章节树 ────────────────────────────────────────────────

/**
 * 解析章节树 HTML。
 *
 * - 章节节点：`<div class="chapter_item" id="cur{chapterId}" title="第一课时">`
 * - 单元节点：`<div class="chapter_item" id="">`（里面是 `.catalog_name .clicktitle span[title="第一单元"]`）
 * - 课程级令牌：`#enc` 的 value
 */
export function parseChapterTree(html: string): {
  chapters: ChapterItem[];
  enc: string | null;
  courseId: string | null;
  clazzId: string | null;
  cpi: string | null;
  /** 页面是否明确说"没有章节内容"（2026-11-05 加）。 */
  empty: boolean;
  /** 已完成任务点数（页头「已完成任务点: X/Y」里的 X，2026-12-16 加）。 */
  pointsDone: number;
  /** 任务点总数。 */
  pointsTotal: number;
} {
  const enc = inputValueById(html, "enc");
  const courseId = inputValueById(html, "courseId");
  const clazzId = inputValueById(html, "clazzId");
  const cpi = inputValueById(html, "cpi");

  /**
   * ⚠️ **识别"这门课确实没有章节"**（2026-11-05 实测）。
   *
   * 新版学习通（fanyaChapter 结构）在没有内容时会渲染：
   *   `<h2>已完成任务点: 0/0</h2>` + `class="nodata"` + 无任何章节行
   *
   * 这时**不是解析失败**，而是这门课真的没东西可刷。
   * 必须区分开，否则用户永远看到"拉不到章节"（以为是 bug）。
   */
  const hasNoData = /class=["'][^"']*nodata["']/i.test(html);
  const zeroTotal = /已完成任务点[：:]\s*<span[^>]*>\s*0\s*<\/span>\s*\/\s*0/i.test(html) ||
    /已完成任务点[：:]\s*0\s*\/\s*0/i.test(html);

  /**
   * ⚠️ **章节解析加固**（2026-11-05）。
   *
   * 实测（Android 16 + 新版学习通）：
   *   章节页响应 16566 字节，`chapter_item=true`（页面里确实有章节元素），
   *   但 `parseChapterTree` 返回 0 章节 —— 用户看到"所有课都没有刷课任务"。
   *
   * 原因：老逻辑要求 `id.startsWith("cur")` 才算章节：
   *   `<div class="chapter_item" id="cur12345">`
   * 但**新版页面 id 前缀变了**（可能是 `chapter12345` / 纯数字 / 带其它前缀），
   * 于是全部被当成"单元节点"跳过。
   *
   * 现在：只要**有 chapter_item class 且有可用的 id / onclick 参数**就当章节，
   * 只有确实没 id、也没可解析标识时才算单元节点。
   */
  /**
   * ⚠️ **章节解析：兼容新旧两套结构**（2026-11-05 第六轮加固）。
   *
   * ## 诊断发现
   *
   * 实测页面类名清单里有：
   *   `fanyaChapter, chapter_head, chapter_body, xs_table,
   *    chapter_th, chapter_th_mulu, chapter_th_renwu, chapter_td, ...`
   *
   * —— 完全没有 `chapter_item`！
   *
   * 说明**新版学习通把章节树换成了表格结构**（`chapter_td` / `chapter_tr`），
   * 而老王牌解析器只认 `chapter_item`，所以永远返回 0 章。
   * 这就是「所有课都 0/0 任务点」的真正原因。
   *
   * ## 现在的策略
   *
   * 依次尝试三种结构，哪种先解析出章节就用哪种：
   *  ① **新版表格**：`<tr ... class="chapter_tr">` 或含 `chapter_td` 的行
   *  ② **老版 div**：`<div class="chapter_item" id="cur12345">`
   *  ③ **兜底**：任何带 `onclick="toOld(...)"` / `toNew(...)` 的元素
   */
  const chapters: ChapterItem[] = [];
  let unit = "";

  // ── ① 新版表格结构 ─────────────────────────────────────
  {
    // 以 <tr> 为行边界（新版章节表）
    const rowRe = /<tr[\s\S]*?(?=<tr|<\/table>|<\/body>)/gi;
    for (const m of html.matchAll(rowRe)) {
      const block = m[0];
      if (!/chapter_td|chapter_tr|onclick\s*=\s*["'][^"']*to(?:Old|New)/i.test(block)) continue;

      // 章节 id：优先 onclick 里的 toOld/toNew 第二/三参数，其次 id / data 属性
      let chapterId =
        /\bto(?:Old|New)\s*\(\s*['"][^'"]*['"]\s*,\s*['"]?(\d+)['"]?/i.exec(block)?.[1] ??
        /\bto(?:Old|New)\s*\(\s*['"]?(\d{5,})['"]?/i.exec(block)?.[1] ??
        "";
      if (!chapterId) {
        const idAttr = /\bid=["'](?:cur)?(\d+)["']/i.exec(block)?.[1] ?? "";
        if (idAttr) chapterId = idAttr;
      }
      if (!chapterId) continue;

      // 标题：优先 title 属性，其次 chapter_td 里的文本
      const titleAttr = /\btitle=["']([^"']+)["']/i.exec(block)?.[1];
      const tdText =
        /<td[^>]*class=["'][^"']*chapter_td[^"']*["'][^>]*>([\s\S]*?)<\/td>/i.exec(block)?.[1] ?? "";
      const title = titleAttr ? decodeEntities(titleAttr) : stripTags(tdText);

      // 序号：chapter_th_mulu 里的数字
      const idx =
        /<td[^>]*class=["'][^"']*chapter_th_mulu[^"']*["'][^>]*>([\s\S]*?)<\/td>/i.exec(block)?.[1] ?? "";

      if (!title && !chapterId) continue;
      chapters.push({
        chapterId,
        title: title.trim(),
        index: stripTags(idx).trim(),
        unit,
        finished: chapterFinished(block),
      });
    }
  }

  // ── ② 老版 div 结构（保留原逻辑，作为兼容）──────────────
  if (chapters.length === 0) {
    const re = /<div[^>]*class="[^"]*chapter_item[^"]*"[\s\S]*?(?=<div[^>]*class="[^"]*chapter_item|<\/body>)/gi;
    for (const m of html.matchAll(re)) {
      const block = m[0];
      const idm = /<div[^>]*\bid="([^"]*)"/i.exec(block);
      const rawId = idm?.[1] ?? "";

      // 序号（.catalog_sbar 的文本）
      const sbar = /<span[^>]*class="[^"]*catalog_sbar[^"]*"[^>]*>([\s\S]*?)<\/span>/i.exec(block)?.[1] ?? "";
      // 标题
      const titleAttr = /<div[^>]*\bclass="[^"]*chapter_item[^"]*"[^>]*\btitle="([^"]*)"/i.exec(block)?.[1];
      const nameSpan = /<span[^>]*\btitle="([^"]*)"[^>]*>([\s\S]*?)<\/span>/i.exec(block);

      /**
       * 章节 id 的提取（多形态兜底）：
       *  ① `id="cur12345"` → 老版，去掉 `cur` 前缀
       *  ② `id="chapter12345"` → 新版可能的前缀
       *  ③ `onclick="toOld(...,'12345',...)"` 里的 chapterId
       *  ④ 纯数字 id
       */
      let chapterId = "";
      let isChapter = false;
      if (rawId.startsWith("cur")) {
        chapterId = rawId.slice(3);
        isChapter = chapterId.length > 0;
      } else if (/^\d+$/.test(rawId)) {
        chapterId = rawId;
        isChapter = true;
      } else if (rawId) {
        // chapter12345 / c12345 之类：抠末尾数字
        const tail = /\d+$/.exec(rawId)?.[0] ?? "";
        if (tail) {
          chapterId = tail;
          isChapter = true;
        }
      }
      if (!isChapter) {
        // onclick 里找 toOld(..., 'chapterId', ...) 或 toNew(..., 'chapterId', ...)
        const oc =
          /\bto(?:Old|New)\s*\(\s*['"][^'"]*['"]\s*,\s*['"]?(\d+)['"]?/i.exec(block)?.[1] ??
          /\bchapterId\s*[:=]\s*['"]?(\d+)['"]?/i.exec(block)?.[1] ??
          "";
        if (oc) {
          chapterId = oc;
          isChapter = true;
        }
      }

      if (!isChapter || !chapterId) {
        // 单元节点（没有可用 id）→ 记下当前单元名，后续章节归到它下面
        const unitName = nameSpan?.[1] ?? "";
        if (unitName) unit = stripTags(unitName);
        continue;
      }

      chapters.push({
        chapterId,
        title: titleAttr ? decodeEntities(titleAttr) : stripTags(nameSpan?.[2] ?? ""),
        index: stripTags(sbar),
        unit,
        finished: chapterFinished(block),
      });
    }
  }

  // ── ③ 兜底：任何带 toOld/toNew 的元素 ────────────────────
  if (chapters.length === 0) {
    const re = /<[a-z][^>]*onclick=["'][^"']*to(?:Old|New)\([^"']*["'][^>]*>([\s\S]{0,300}?)<\/[a-z]+>/gi;
    const seen = new Set<string>();
    for (const m of html.matchAll(re)) {
      const block = m[0];
      const cid = /\bto(?:Old|New)\s*\([^)]*?(\d{5,})/i.exec(block)?.[1] ?? "";
      if (!cid || seen.has(cid)) continue;
      seen.add(cid);
      const title = stripTags(m[1] ?? "").trim();
      chapters.push({ chapterId: cid, title, index: "", unit, finished: chapterFinished(block) });
    }
  }

  const pts = parsePointsProgress(html);
  return {
    chapters,
    enc,
    courseId,
    clazzId,
    cpi,
    // 明确"没内容" = nodata 标记 或 0/0 任务点（且确实一个章节都没解析出来）
    empty: chapters.length === 0 && (hasNoData || zeroTotal),
    pointsDone: pts.done,
    pointsTotal: pts.total,
  };
}

// ── 从活的 DOM 解析章节 ────────────────────────────────────

/**
 * **从当前页面 DOM 解析章节树**（2026-11-06 新增 · 解决跨域 fetch 失败）。
 *
 * ## 为什么必须有这个
 *
 * 之前用 `fetch()` 拉章节 HTML，两条路都走不通：
 *
 *  1. **跨域**：`fetch("https://mooc1.chaoxing.com/visit/stucoursemiddle…")`
 *     在 `mooc2-ans.chaoxing.com` 页面上执行 → 同源策略拦截 →
 *     `Failed to fetch`（实测就是这个）。
 *  2. **参数错**：自己拼 `cpi`/`enc` → 服务端返回 783 字节
 *     `<p>参数验证不通过</p>`。
 *
 * ## 现在的解法
 *
 * **让 WebView 真的导航到那个 URL**（浏览器行为，不受同源限制），
 * 页面自己跳转到 `mooc2-ans/mycourse/stu` 并渲染出章节 DOM，
 * 然后我们**直接读活的 DOM**。
 *
 * @param root 搜索范围（默认整个 document）
 */
export function parseChaptersFromDom(root?: ParentNode): {
  chapters: ChapterItem[];
  enc: string | null;
  courseId: string | null;
  clazzId: string | null;
  cpi: string | null;
  pointsDone: number;
  pointsTotal: number;
} {
  const scope: ParentNode = root ?? document;
  const pick = (id: string): string | null => {
    const el = scope.querySelector<HTMLInputElement>(`#${id}`);
    return el?.value?.trim() || null;
  };
  const enc = pick("enc");
  const courseId = pick("courseId");
  const clazzId = pick("clazzId");
  const cpi = pick("cpi");

  const chapters: ChapterItem[] = [];
  const unit = "";

  /**
   * 收集所有"看起来像章节行"的元素。
   *
   * 学习通新版章节列表用的是**表格**结构（`chapter_td` / `chapter_tr`），
   * 老版是 `div.chapter_item`。这里两种都试，
   * 并且**用 onclick 里的 chapterId 作为唯一判据**（最可靠）。
   */
  const seen = new Set<string>();
  /** 从活的 DOM 章节行判定是否已完成（标记说明见 ChapterItem.finished）。 */
  const finishedOf = (el: Element): boolean => {
    const row = el.closest(".chapter_item, li, tr") ?? el;
    if (/icon_yiwanc/i.test(row.className)) return true;
    const tip = row.querySelector(".bntHoverTips")?.textContent?.trim() ?? "";
    if (tip === "已完成") return true;
    const pendEl = row.querySelector(".catalog_points_yi");
    if (pendEl) {
      const n = Number((pendEl.textContent ?? "").trim());
      if (!Number.isNaN(n)) return n === 0;
    }
    return false;
  };
  const pushChapter = (chapterId: string, title: string, index: string, finished: boolean) => {
    if (!chapterId || seen.has(chapterId)) return;
    seen.add(chapterId);
    chapters.push({ chapterId, title: title.trim(), index: index.trim(), unit, finished });
  };

  // ① 带 onclick="toOld(...)" / "toNew(...)" 的元素 —— 最可靠的判据
  const clickables = scope.querySelectorAll<HTMLElement>(
    "[onclick*='toOld'], [onclick*='toNew'], [onclick*='toChapter'], [onclick*='chapter']",
  );
  for (const el of clickables) {
    const onclick = el.getAttribute("onclick") ?? "";
    // toOld(courseId, chapterId, clazzId, enc) / toNew(...)
    const m =
      /to(?:Old|New)\s*\(\s*['"][^'"]*['"]\s*,\s*['"]?(\d{4,})['"]?/i.exec(onclick) ??
      /to(?:Old|New)\s*\(\s*['"]?(\d{4,})['"]?/i.exec(onclick) ??
      /\bchapterId\s*[:=]\s*['"]?(\d{4,})['"]?/i.exec(onclick) ??
      /\bid=["'](\d{4,})["']/i.exec(el.getAttribute("id") ?? "") ??
      "";
    const chapterId = m?.[1] ?? "";
    if (!chapterId) continue;
    // 标题：title 属性 → 自身文本 → 内部 span[title]
    const title =
      el.getAttribute("title") ||
      el.querySelector("[title]")?.getAttribute("title") ||
      el.textContent ||
      "";
    // 序号
    const idxEl = el.querySelector(".catalog_sbar, .chapter_th_mulu, .catalog_ressbar");
    pushChapter(chapterId, stripTags(title), idxEl?.textContent ?? "", finishedOf(el));
  }

  // ② 表格结构兜底：`<tr>` 里带 chapter_td 的行
  if (chapters.length === 0) {
    const rows = scope.querySelectorAll("tr");
    for (const row of rows) {
      if (!row.querySelector(".chapter_td, .chapter_tr")) continue;
      const idm =
        /to(?:Old|New)\s*\([^)]*?(\d{4,})/i.exec(row.getAttribute("onclick") ?? "") ??
        /to(?:Old|New)\s*\([^)]*?(\d{4,})/i.exec(row.innerHTML) ??
        /\bchapterId["'\s:=]+(\d{4,})/i.exec(row.innerHTML) ??
        "";
      const chapterId = idm?.[1] ?? "";
      if (!chapterId || seen.has(chapterId)) continue;
      const title =
        row.querySelector(".chapter_td[title]")?.getAttribute("title") ??
        row.querySelector(".chapter_td")?.textContent ??
        row.textContent ??
        "";
      const idx = row.querySelector(".chapter_th_mulu")?.textContent ?? "";
      pushChapter(chapterId, stripTags(title), stripTags(idx), finishedOf(row));
    }
  }

  // 页头「已完成任务点: 10/26」—— 服务端记账的真实进度（2026-12-16）
  const headText = ((scope as ParentNode).querySelector?.(".xs_head_name")?.textContent ?? "").replace(/\s+/g, "");
  const hm = /已完成任务点[：:](\d+)\/(\d+)/.exec(headText);
  const pointsDone = hm ? Number(hm[1]) || 0 : 0;
  const pointsTotal = hm ? Number(hm[2]) || 0 : 0;

  return { chapters, enc, courseId, clazzId, cpi, pointsDone, pointsTotal };
}

// ── 任务卡片 ──────────────────────────────────────────────

/** 从 otherInfo 里解析任务 id（形如 `jobid=123&...` 或 `nodeId_xxx-123`）。 */
export function parseJobId(otherInfo: string): string {
  const m = /jobid[=:]\s*"?(\d+)/i.exec(otherInfo);
  if (m?.[1]) return m[1];
  const n = /nodeId_[^-]+-(\d+)/.exec(otherInfo);
  return n?.[1] ?? "";
}

/**
 * **从 `knowledge/cards` 页的 `mArg` JSON 里解析任务**（2026-11-07 加）。
 *
 * ## 为什么需要这条新路径
 *
 * 实测 `knowledge/cards`（26885 字节）里**没有 `div.job`** ——
 * 老解析器找 `class="job"` + `otherInfo` 属性，全落空（`class="job": 0` 次）。
 *
 * 真实数据结构是页面里的一段 JS：
 *
 * ```js
 * (function(){ mArg = "";
 *   try { mArg = {"hiddenConfig":false,"isMirror":false,"attachments":[
 *     {"otherInfo":"nodeId_1130782242-cpi_414308353-rt_1-ds_0-ff_1-be_0_0-vt_1-v_6-enc_f431...",
 *      "mid":"1235009167333177289333926","type":"video","begins":0,
 *      "jobid":"1772893393739169","doublespeed":0,...}]} } catch(e){}
 * ```
 *
 * 所以正确做法是**抠出 `mArg = {...}` 这段 JSON 再 `JSON.parse`**，
 * 直接读 `attachments[]` 的 `type` / `jobid` / `otherInfo`。
 *
 * ## 与解析 HTML 的关系
 *
 * 两条都试：先走 `mArg`（新结构，可靠），失败退回 `parseTaskCards(html)`
 * （老结构，兼容其他课程的页面版本）。
 */
export function parseTasksFromCardsPage(html: string): ShuakeTask[] {
  const out: ShuakeTask[] = [];
  const seen = new Set<string>();

  /**
   * 抠 `mArg = {` 到与之配对的 `}`。
   *
   * 用括号计数而不是正则 —— JSON 里嵌套很深的 `{}`，正则处理不了。
   * 字符串里的花括号也要跳过（`"name":"五年规划牛在哪.mp4"` 这类一般没有花括号，
   * 但 `otherInfo` 里可能带，所以做个简单的引号状态机）。
   */
  const start = html.indexOf("mArg = {");
  if (start < 0) {
    // 也试 `mArg={`（没有空格）
    const alt = html.indexOf("mArg={");
    if (alt < 0) return out;
    var jsonStart = alt + "mArg=".length;
  } else {
    var jsonStart = start + "mArg = ".length;
  }

  let depth = 0;
  let inStr = false;
  let esc = false;
  let jsonEnd = -1;
  for (let i = jsonStart; i < html.length; i++) {
    const ch = html[i];
    if (inStr) {
      if (esc) esc = false;
      else if (ch === "\\") esc = true;
      else if (ch === '"') inStr = false;
      continue;
    }
    if (ch === '"') {
      inStr = true;
      continue;
    }
    if (ch === "{") depth++;
    else if (ch === "}") {
      depth--;
      if (depth === 0) {
        jsonEnd = i + 1;
        break;
      }
    }
  }
  if (jsonEnd < 0) return out;

  let parsed: { attachments?: unknown };
  try {
    parsed = JSON.parse(html.slice(jsonStart, jsonEnd)) as { attachments?: unknown };
  } catch {
    return out;
  }
  const atts = parsed.attachments;
  if (!Array.isArray(atts)) return out;

  for (const raw of atts) {
    if (typeof raw !== "object" || raw === null) continue;
    const a = raw as Record<string, unknown>;
    const jobId = String(a["jobid"] ?? a["jobId"] ?? "").trim();
    if (!jobId || seen.has(jobId)) continue;
    seen.add(jobId);

    /**
     * `type` 字段就是任务类型：video / document / work / audio / **read** …
     *
     * ⚠️ **`read` 必须单独认出来**（2026-12-18 加，修「马原最后一章不动了」）：
     * 马原最后一章唯一剩下的任务点是超星思政图书阅读：
     * ```json
     * {"jobid":"read-234909587","type":"read","job":true}
     * ```
     * 旧代码只认 video/document/work/audio → 落到 `OTHER` → UI 显示「其它 · 要人工处理」，
     * 刷课里也没有对应分支，于是这一章永远 0%。
     */
    const t = String(a["type"] ?? "").toLowerCase();
    let type = "OTHER";
    if (t.includes("video")) type = "VIDEO";
    else if (t.includes("document")) type = "Document";
    else if (t.includes("work")) type = "Work";
    else if (t.includes("audio")) type = "Audio";
    else if (t.includes("read")) type = "Read";
    /** `type` 缺省时按 jobid 前缀兜底：`read-<id>` = 图书阅读，`video-` = 视频。 */
    else if (/^read-/i.test(jobId)) type = "Read";
    else if (/^video-/i.test(jobId)) type = "VIDEO";
    else if (/^doc/i.test(jobId)) type = "Document";

    /** 标题优先 `property.name`，其次 `otherInfo` 里的文件名线索。 */
    const name =
      String(
        (a["property"] as Record<string, unknown> | undefined)?.["name"] ??
          a["name"] ??
          a["title"] ??
          "",
      ).trim() ||
      String(a["objectId"] ?? "").trim() ||
      jobId;

    const dur = Number(a["duration"] ?? a["videoDuration"] ?? 0);

    /**
     * **完成态判定（2026-11-28 真机核实后修正）**。
     *
     * 真机附件 keys：begins / jobid / otherInfo / ends / jtoken / property / mid / enc /
     * **job** / type / aid —— **没有** `finish` / `finished` 字段。
     *
     * 服务端（documentJob.js `checkJobFinish` / `hasJobToFinish`）用附件的 `job` 字段
     * 判定：`item.job` 有值（true / 非空）= 还有任务要做；`item.job` 缺省 / 空 / false
     * = 已完成。完成后模块容器还会加 `.ans-job-finished` 类。
     *
     * ⚠️ 作业（Work）/ 认不出的类型不套「!hasJob 即完成」：这类附件本来就不带 job 记录，
     * 只能靠显式完成标记，否则会被误归到「已完成」里隐藏掉。
     */
    const jobRaw = a["job"];
    const hasJob =
      jobRaw !== undefined && jobRaw !== null && jobRaw !== "" && jobRaw !== false;
    const explicitDone = Boolean(a["finish"] ?? a["finished"]);
    const finished =
      explicitDone || ((type === "VIDEO" || type === "Document" || type === "Audio") && !hasJob);

    out.push({
      jobId,
      type,
      title: name.slice(0, 60),
      duration: Number.isFinite(dur) && dur > 0 ? dur : null,
      finished,
      /** 视频地址（attachments 里可能有 `objectId`/`url`，先留空，页面自己会加载）。 */
      url: String(a["url"] ?? a["objectId"] ?? "") || null,
      /** 原始 JSON 片段，便于后续从这里取 more 参数。 */
      raw: JSON.stringify(a).slice(0, 500),
    });
  }
  return out;
}

/**
 * 解析任务卡片 HTML。
 *
 * 每个任务是 `<div class="job ans-job-icon xxx" otherInfo="jobid=1001&...">`
 */
export function parseTaskCards(html: string): ShuakeTask[] {
  const out: ShuakeTask[] = [];
  const seen = new Set<string>();

  const re = /<div[^>]*class="[^"]*\bjob\b[^"]*"[^>]*>/gi;
  for (const m of html.matchAll(re)) {
    const tag = m[0];
    // otherInfo 可能在标签后面（属性顺序不定）→ 取标签后的一段
    const tail = html.slice(m.index, m.index + 1200);
    const oiRaw = /otherInfo="([^"]*)"/i.exec(tag)?.[1] ?? /otherInfo="([^"]*)"/i.exec(tail)?.[1] ?? "";
    const raw = decodeEntities(oiRaw);
    const jobId = parseJobId(raw);
    if (!jobId || seen.has(jobId)) continue;
    seen.add(jobId);

    // 块的完整内容（到下一个 job 或结束）
    const block = html.slice(m.index, m.index + 2000);
    const text = stripTags(block).slice(0, 80);

    const cls = tag.toLowerCase();
    let type = "OTHER";
    if (cls.includes("video")) type = "VIDEO";
    else if (cls.includes("document")) type = "Document";
    else if (cls.includes("work")) type = "Work";
    else if (cls.includes("audio")) type = "Audio";
    else if (cls.includes("read")) type = "Read";
    else if (/video/i.test(raw)) type = "VIDEO";
    else if (/document/i.test(raw)) type = "Document";
    else if (/readv2job|"type":"read"/i.test(raw)) type = "Read";
    else if (/^read-/i.test(jobId)) type = "Read";

    const finished = cls.includes("ans-job-finished") || /已完成|finished/i.test(cls);

    const durMatch = /duration["':=\s]+(\d+)/i.exec(raw);
    const urlMatch = /(https?:\/\/[^"'\s&]+)/.exec(raw);

    out.push({
      jobId,
      type,
      title: text,
      duration: durMatch ? Number(durMatch[1]) : null,
      finished,
      url: urlMatch?.[1] ?? null,
      raw: raw.slice(0, 800),
    });
  }
  return out;
}

/**
 * 这个任务能不能"自动刷"（只做页面级操作，不伪造上报）。
 *
 * | 类型 | 能自动 | 原因 |
 * |---|---|---|
 * | VIDEO / Audio | ✅ | 设倍速 + 保持播放，页面自己上报进度 |
 * | Document | ✅ | 页面级翻页/停留即可（等价于人工读完） |
 * | Read（图书阅读） | ✅ | 点「去阅读」进阅读器 + 保持翻阅，阅读时长由服务端按真实时长累计 |
 * | Work | ❌ | 是作业题，要走 AI 作答流程（不在刷课范围） |
 * | 其它 | ❌ | 认不出来就交给人 |
 */
export function isAutoable(task: ShuakeTask): { ok: boolean; reason?: string } {
  if (task.finished) return { ok: false, reason: "已完成" };
  if (task.type === "VIDEO" || task.type === "Audio") return { ok: true };
  if (task.type === "Document") return { ok: true };
  /** 图书阅读：能自动打开并翻阅，但是**按真实阅读时长**记任务点，急不来。 */
  if (task.type === "Read") return { ok: true };
  if (task.type === "Work") return { ok: false, reason: "是作业题，不在刷课范围" };
  return { ok: false, reason: "认不出的任务类型" };
}
