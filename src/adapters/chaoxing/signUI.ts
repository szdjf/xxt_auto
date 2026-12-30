/**
 * 签到悬浮面板（纯 DOM，无外部依赖）。
 *
 * 职责：把 sign.ts 的能力暴露成一个可操作的界面：
 *  1) 「列出签到」→ 遍历课程，显示进行中的签到活动；
 *  2) 每个活动按类型给出输入项（位置填坐标、二维码填 enc、签到码填码、拍照填 objectId）；
 *  3) 「签到」→ 调 SignClient.sign()，把服务端回执显示出来；
 *  4) 面板可折叠、可拖动、位置记忆到 localStorage。
 *
 * 设计取舍：
 *  - 不自动签到、不常驻轮询：每次操作都由用户显式点击，避免后台风控风险。
 *  - 坐标 / enc 由用户填写：脚本只构造请求，不替用户决定签到位置。
 */

import { SignClient, currentUid, type SignActivity, type SignResult, type SignSubmitParams } from "./sign";

const PANEL_ID = "xxt-sign-panel";
const STYLE_ID = "xxt-sign-style";
const POS_KEY = "xxt-sign-panel-pos";

const TYPE_LABEL: Record<string, string> = {
  general: "普通",
  qrcode: "二维码",
  gesture: "手势",
  location: "位置",
  code: "签到码",
  photo: "拍照",
  unknown: "未知",
};

let client: SignClient | null = null;

function ensureStyle(): void {
  if (document.getElementById(STYLE_ID)) return;
  const s = document.createElement("style");
  s.id = STYLE_ID;
  s.textContent = `
#${PANEL_ID}{position:fixed;z-index:2147483647;width:340px;max-height:70vh;overflow:auto;
  background:rgba(18,20,26,.96);color:#e8eaed;border:1px solid #3c4043;border-radius:12px;
  box-shadow:0 8px 30px rgba(0,0,0,.5);font:13px/1.5 -apple-system,"Segoe UI",Roboto,sans-serif;}
#${PANEL_ID} .xhd{padding:10px 12px;cursor:move;display:flex;align-items:center;gap:8px;
  background:#202124;border-bottom:1px solid #3c4043;border-radius:12px 12px 0 0;user-select:none}
#${PANEL_ID} .xhd b{flex:1;font-size:14px}
#${PANEL_ID} .xhd button{background:#3c4043;color:#e8eaed;border:0;border-radius:6px;
  padding:2px 8px;cursor:pointer;font-size:12px}
#${PANEL_ID} .xbd{padding:12px}
#${PANEL_ID} button.act{background:#1a73e8;color:#fff;border:0;border-radius:6px;
  padding:6px 12px;cursor:pointer;font-size:13px;margin:2px 4px 2px 0}
#${PANEL_ID} button.act:hover{background:#1765cc}
#${PANEL_ID} button.act:disabled{background:#555;cursor:not-allowed}
#${PANEL_ID} .item{border:1px solid #3c4043;border-radius:8px;padding:8px;margin:8px 0;background:#26282d}
#${PANEL_ID} .item .t{font-weight:600;margin-bottom:4px}
#${PANEL_ID} .item .m{color:#9aa0a6;font-size:12px}
#${PANEL_ID} .item input{width:calc(100% - 8px);box-sizing:border-box;background:#131417;color:#e8eaed;
  border:1px solid #3c4043;border-radius:5px;padding:5px 6px;margin:4px 0;font-size:12px}
#${PANEL_ID} .log{white-space:pre-wrap;word-break:break-all;font:11px/1.5 ui-monospace,Menlo,Consolas,monospace;
  color:#b8c1cc;background:#131417;border-radius:6px;padding:8px;margin-top:8px;max-height:180px;overflow:auto}
#${PANEL_ID} .ok{color:#81c995}#${PANEL_ID} .bad{color:#f28b82}
`;
  document.head.appendChild(s);
}

function makePanel(): HTMLElement {
  ensureStyle();
  let panel = document.getElementById(PANEL_ID);
  if (panel) return panel;
  panel = document.createElement("div");
  panel.id = PANEL_ID;
  panel.innerHTML = `
    <div class="xhd" id="xhd">
      <b>学习通签到 · 本地版</b>
      <button id="xmin" title="折叠">−</button>
      <button id="xclose" title="关闭">×</button>
    </div>
    <div class="xbd" id="xbd">
      <div>
        <button class="act" id="xlist">列出进行中的签到</button>
        <button class="act" id="xwho">我是谁</button>
      </div>
      <div id="xitems"></div>
      <div class="log" id="xlog">就绪。登录态取浏览器当前会话，无需填账号密码。</div>
    </div>`;
  document.body.appendChild(panel);

  // 位置记忆
  try {
    const pos = JSON.parse(localStorage.getItem(POS_KEY) || "null") as { left: number; top: number } | null;
    if (pos) {
      panel.style.left = pos.left + "px";
      panel.style.top = pos.top + "px";
      panel.style.right = "auto";
    } else {
      panel.style.right = "16px";
      panel.style.top = "16px";
    }
  } catch {
    panel.style.right = "16px";
    panel.style.top = "16px";
  }

  bindDrag(panel);
  return panel;
}

function bindDrag(panel: HTMLElement): void {
  const hd = panel.querySelector<HTMLElement>("#xhd");
  if (!hd) return;
  let dragging = false;
  let ox = 0;
  let oy = 0;
  hd.addEventListener("mousedown", (e) => {
    if ((e.target as HTMLElement).tagName === "BUTTON") return;
    dragging = true;
    const r = panel.getBoundingClientRect();
    ox = e.clientX - r.left;
    oy = e.clientY - r.top;
    panel.style.right = "auto";
  });
  document.addEventListener("mousemove", (e) => {
    if (!dragging) return;
    const left = Math.min(Math.max(0, e.clientX - ox), window.innerWidth - panel.offsetWidth);
    const top = Math.min(Math.max(0, e.clientY - oy), window.innerHeight - 40);
    panel.style.left = left + "px";
    panel.style.top = top + "px";
  });
  document.addEventListener("mouseup", () => {
    if (!dragging) return;
    dragging = false;
    try {
      localStorage.setItem(POS_KEY, JSON.stringify({ left: panel.offsetLeft, top: panel.offsetTop }));
    } catch { /* ignore */ }
  });
}

function log(panel: HTMLElement, msg: string): void {
  const el = panel.querySelector<HTMLElement>("#xlog");
  if (!el) return;
  const t = new Date().toLocaleTimeString();
  el.textContent = `[${t}] ${msg}\n` + el.textContent;
}

function inputFor(act: SignActivity): string {
  switch (act.type) {
    case "location":
      return `<input data-k="latitude" placeholder="纬度 lat（BD-09 百度坐标）">
              <input data-k="longitude" placeholder="经度 lng（BD-09 百度坐标）">
              <input data-k="address" placeholder="显示地址（教师端可见，可留空）">`;
    case "qrcode":
      return `<input data-k="enc" placeholder="二维码 enc（扫码文本或纯 enc）">`;
    case "code":
      return `<input data-k="signCode" placeholder="签到码">`;
    case "photo":
      return `<input data-k="objectId" placeholder="云盘图片 objectId">`;
    default:
      return `<div class="m">普通/手势签到无需额外参数，直接点签到。</div>`;
  }
}

function renderActivities(panel: HTMLElement, acts: SignActivity[]): void {
  const box = panel.querySelector<HTMLElement>("#xitems");
  if (!box) return;
  box.innerHTML = "";
  if (!acts.length) {
    box.innerHTML = `<div class="m">没有找到进行中的签到（或登录态失效/被限流）。</div>`;
    return;
  }
  for (const act of acts) {
    const item = document.createElement("div");
    item.className = "item";
    const start = act.startTime ? new Date(act.startTime).toLocaleTimeString() : "?";
    item.innerHTML = `
      <div class="t">${TYPE_LABEL[act.type] ?? act.type} · ${escapeHtml(act.name)}
        <span class="m">#${act.activeId}</span></div>
      <div class="m">课程 ${act.courseId} / 班级 ${act.classId} · 开始 ${start}</div>
      ${inputFor(act)}
      <button class="act xgo">签到</button>`;
    const go = item.querySelector<HTMLButtonElement>(".xgo");
    go?.addEventListener("click", async () => {
      if (!client) return;
      go.disabled = true;
      go.textContent = "提交中…";
      const params: SignSubmitParams = {};
      item.querySelectorAll<HTMLInputElement>("input[data-k]").forEach((inp) => {
        const k = inp.getAttribute("data-k") as keyof SignSubmitParams;
        (params as Record<string, string>)[k] = inp.value.trim();
      });
      try {
        const res: SignResult = await client.sign(act, params);
        log(panel, `${TYPE_LABEL[act.type]} #${act.activeId}: ${res.message}（raw=${res.raw}）`);
        log(panel, res.trace.join("\n"));
        go.textContent = res.ok ? "已成功" : "重试";
        go.className = "act " + (res.ok ? "ok" : "bad");
      } catch (e) {
        log(panel, "异常：" + (e instanceof Error ? e.message : String(e)));
        go.textContent = "重试";
      } finally {
        go.disabled = false;
      }
    });
    box.appendChild(item);
  }
}

function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c] ?? c));
}

/** 切换面板显示（供命令调用）。 */
export function toggleSignPanel(): void {
  const panel = makePanel();
  if (!client) client = new SignClient();
  panel.style.display = panel.style.display === "none" ? "block" : "none";
  if (panel.style.display === "block") log(panel, "面板已打开");
}

/** 打开面板并立即列出签到（供命令调用）。 */
export async function openSignPanelAndList(): Promise<void> {
  const panel = makePanel();
  if (!client) client = new SignClient();
  panel.style.display = "block";
  log(panel, "正在扫描课程签到…");
  try {
    const { activities, trace } = await client.listAllSignins();
    log(panel, trace.join("\n"));
    renderActivities(panel, activities);
    log(panel, `共 ${activities.length} 个进行中的签到`);
  } catch (e) {
    log(panel, "扫描失败：" + (e instanceof Error ? e.message : String(e)));
  }
}

/** 注入面板（默认不显示，等待命令打开）。 */
export function installSignPanel(): void {
  if (document.getElementById(PANEL_ID)) return;
  const panel = makePanel();
  panel.style.display = "none";

  panel.querySelector<HTMLButtonElement>("#xlist")?.addEventListener("click", async () => {
    log(panel, "正在扫描课程签到…");
    try {
      const c = client ?? (client = new SignClient());
      const { activities, trace } = await c.listAllSignins();
      log(panel, trace.join("\n"));
      renderActivities(panel, activities);
      log(panel, `共 ${activities.length} 个进行中的签到`);
    } catch (e) {
      log(panel, "扫描失败：" + (e instanceof Error ? e.message : String(e)));
    }
  });
  panel.querySelector<HTMLButtonElement>("#xwho")?.addEventListener("click", async () => {
    try {
      const c = client ?? (client = new SignClient());
      const name = await c.whoami();
      log(panel, `当前 uid=${currentUid() || "?"} 姓名=${name || "(未取到)"}`);
    } catch (e) {
      log(panel, "取姓名失败：" + (e instanceof Error ? e.message : String(e)));
    }
  });
  panel.querySelector<HTMLButtonElement>("#xmin")?.addEventListener("click", () => {
    const bd = panel.querySelector<HTMLElement>("#xbd");
    if (bd) bd.style.display = bd.style.display === "none" ? "block" : "none";
  });
  panel.querySelector<HTMLButtonElement>("#xclose")?.addEventListener("click", () => {
    panel.style.display = "none";
  });
}
