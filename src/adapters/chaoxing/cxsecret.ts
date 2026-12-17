/**
 * **`font-cxsecret` 混淆字体还原**（2026-12-17 新增）。
 *
 * ## 问题
 *
 * 学习通的章节测验会把题干/选项里的汉字**替换成一批"假字"**，再挂一套内联
 * `data:application/font-ttf` 的定制字体，让这些假字**显示成真字**。
 * 所以人眼看到的是正常题目，而 HTML 里是这样的：
 *
 * ```html
 * <div class="clearfix font-cxsecret fontLabel">
 *   <span class="newZy_TItle">【单选题】</span>婸揙揘能揕出揝揖揜（）。</div>
 * ```
 *
 * 抓到的字体是 12 KB 的 TTF、`post` 表版本 3.0（**没有字形名**），拿不到
 * 「假字 → 真字」对照表；不还原的话 AI 只能读到乱码，一题都答不出来。
 *
 * ## 做法
 *
 * 1. 把页面里 `.font-cxsecret` 用到的假字全部收集起来（去重）；
 * 2. 用**页面自己的字体**把这些字画成一张带编号的字形图（canvas）；
 * 3. 交给视觉模型认字，得到映射表；
 * 4. 采集整卷前，先把 HTML 里的假字全部换成真字，后面就按普通题走。
 *
 * 映射按「一份测验」缓存：同一章的题干用词大量重复，一次识别能还原整卷。
 */

/** 假字 → 真字。空对象表示还没有映射。 */
let charMap: Record<string, string> = {};

export function setCxMap(m: Record<string, string>): void {
  charMap = { ...m };
}

export function getCxMap(): Record<string, string> {
  return charMap;
}

export function cxMapSize(): number {
  return Object.keys(charMap).length;
}

/** HTML 里是否打了混淆字体标记。 */
export function hasCxsecret(html: string): boolean {
  return /font-cxsecret/.test(html);
}

/** 单个字符是不是值得送去识别的"假字"（只收中日韩统一表意文字）。 */
export function isCxCandidate(ch: string): boolean {
  return /[\u4e00-\u9fff]/.test(ch);
}

/**
 * 从一段 HTML 里收集所有假字（去重）。
 *
 * 只看带 `font-cxsecret` 的元素 —— 页面里正常文字（如「【单选题】」题型头）
 * 不在这些元素里，收进来只会白白增加识别量。
 */
export function collectCxChars(html: string): string[] {
  const out = new Set<string>();
  try {
    const doc = new DOMParser().parseFromString(html, "text/html");
    const nodes = Array.from(doc.querySelectorAll(".font-cxsecret"));
    for (const n of nodes) {
      for (const ch of n.textContent ?? "") {
        if (isCxCandidate(ch)) out.add(ch);
      }
    }
  } catch {
    /* 解析失败就当没混淆 */
  }
  return Array.from(out);
}

/**
 * 把 HTML/文本里的假字换成真字。
 *
 * 只替换映射表里有的字；表里没有的原样保留（宁可留着乱码，也不要乱猜）。
 */
export function decodeCxText(text: string): string {
  const keys = Object.keys(charMap);
  if (keys.length === 0 || !text) return text;
  const esc = keys
    .map((k) => k.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"))
    .join("");
  if (!esc) return text;
  try {
    return text.replace(new RegExp(`[${esc}]`, "g"), (c) => charMap[c] ?? c);
  } catch {
    return text;
  }
}

/** 清掉映射（换测验时调用，避免上一份卷的字表串味）。 */
export function clearCxMap(): void {
  charMap = {};
}
