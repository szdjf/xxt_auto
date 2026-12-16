"""
视觉模型准确率回归基线（2026-12-07 建，任务 #4）。

## 这个工具解决什么问题

交接单写「图片选择题识别不可靠，要加一个可切换的免费视觉模型通道」——
但前面核对源码发现通道已有 8 个（sensenova / ark / zhipu / siliconflow /
dashscope / openrouter / ollama / custom），`Solver.kt` 还有 OVH / 百炼 /
兜底三条链。真正缺的不是通道，而是**没有人量过哪条链准**。

所以本工具不做「加通道」，只做**同一批样本 × 多条通道的横向打分**，
产出一张可比较的表，让「选哪条链当默认」有依据。

## 样本与真值

样本放 `recon/vision_baseline/samples/<name>.png`，真值写 `samples.json`：

```json
[
  {"name": "captcha_01", "kind": "captcha", "truth": "pSXm",
   "prompt": "识别图中的验证码字符，只输出字符本身。"}
]
```

`kind` 目前两类：
- `captcha`：验证码，逐字符比对（大小写不敏感，因为站点校验本身不区分）
- `transcribe`：题图转写，用字符级相似度打分（无绝对真值时只作横向参考）

## 用法

```bash
python tools/vision_bench.py                 # 跑全部通道
python tools/vision_bench.py --only zhipu    # 只跑某通道
python tools/vision_bench.py --list          # 看有哪些通道和样本
```

Key 从 `E:\\jobfeed\\.env` 与设备 prefs 读；缺失的通道自动跳过（不报错）。
不写入任何凭据到输出文件。
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import sys
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from difflib import SequenceMatcher
from pathlib import Path

ROOT = Path(r"E:\xxt_auto")
SAMPLE_DIR = ROOT / "recon" / "vision_baseline" / "samples"
MANIFEST = ROOT / "recon" / "vision_baseline" / "samples.json"
OUT_DIR = ROOT / "recon" / "vision_baseline"
# Key 来源：老路径 E:\jobfeed\.env 在 2026-12-11 随项目改名搬到了 E:\jobdeck\.env，
# 这里按顺序找，找到第一个存在的就用。
ENV_FILE = Path(r"E:\jobdeck\.env") if Path(r"E:\jobdeck\.env").exists() else Path(r"E:\jobfeed\.env")


# ── 通道定义 ─────────────────────────────────────────────────────


@dataclass
class Channel:
    """一条视觉通道（厂商 + 端点 + 模型）。"""

    key: str
    label: str
    base_url: str
    model: str
    env_var: str = ""
    api_style: str = "openai"  # openai | zhipu
    needs_key: bool = True
    # ⚠️ 每个厂商的 max_tokens 上限不同，必须分别配（2026-12-07 实测踩坑）：
    #    智谱 glm-4v-flash 上限 1024，传 2048 直接 HTTP 400
    #    「max_tokens参数非法：限制数值范围[1,1024]」—— 整条链全灭。
    #    商汤给 2048 才够带思考的模型把 reasoning + content 都写完。
    max_tokens: int = 2048
    extra: dict = field(default_factory=dict)


CHANNELS: list[Channel] = [
    Channel(
        key="zhipu",
        label="智谱 GLM-4V-Flash（免费）",
        base_url="https://open.bigmodel.cn/api/paas/v4/chat/completions",
        model="glm-4v-flash",
        env_var="GLM_API_KEY",
        api_style="zhipu",
        max_tokens=1024,  # 硬上限，不能超
    ),
    # 2026-12-15 新增：智谱官方标「输入/输出/缓存全免费」的视觉模型，
    # 相比 glm-4v-flash 换了新一代架构（GLM-4.6V 系列 9B 版），
    # 用来验证「免费能不能顶掉当前会 BadRequest 的旧链」。
    Channel(
        key="zhipu-46v-flash",
        label="智谱 GLM-4.6V-Flash（完全免费）",
        base_url="https://open.bigmodel.cn/api/paas/v4/chat/completions",
        model="glm-4.6v-flash",
        env_var="GLM_API_KEY",
        api_style="zhipu",
        max_tokens=1024,
    ),
    Channel(
        key="zhipu-47-flash",
        label="智谱 GLM-4.7-Flash（免费文本档·试读图）",
        base_url="https://open.bigmodel.cn/api/paas/v4/chat/completions",
        model="glm-4.7-flash",
        env_var="GLM_API_KEY",
        api_style="zhipu",
        max_tokens=1024,
    ),
    Channel(
        key="zhipu-53-flash",
        label="智谱 GLM-5.3-Flash（试读图）",
        base_url="https://open.bigmodel.cn/api/paas/v4/chat/completions",
        model="glm-5.3-flash",
        env_var="GLM_API_KEY",
        api_style="zhipu",
        max_tokens=1024,
    ),
    Channel(
        key="sensenova",
        label="商汤 sensenova-6.8-flash",
        base_url="https://token.sensenova.cn/v1/chat/completions",
        model="sensenova-6.8-flash",
        env_var="SENSENOVA_API_KEY",
    ),
    # 2026-12-15 新增：商汤账号下新出现的两档，验证是否比 6.8-flash 更会读题图。
    Channel(
        key="sensenova-69",
        label="商汤 sensenova-6.9-flash（新）",
        base_url="https://token.sensenova.cn/v1/chat/completions",
        model="sensenova-6.9-flash",
        env_var="SENSENOVA_API_KEY",
    ),
    Channel(
        key="sensenova-u16",
        label="商汤 sensenova-u1.6-lite（新）",
        base_url="https://token.sensenova.cn/v1/chat/completions",
        model="sensenova-u1.6-lite",
        env_var="SENSENOVA_API_KEY",
    ),
    Channel(
        key="sensenova-lite",
        label="商汤 sensenova-6.8-flash-lite",
        base_url="https://token.sensenova.cn/v1/chat/completions",
        model="sensenova-6.8-flash-lite",
        env_var="SENSENOVA_API_KEY",
    ),
    Channel(
        key="dashscope-omni",
        label="阿里百炼 qwen3.8-omni-flash",
        base_url="https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
        model="qwen3.8-omni-flash",
        env_var="DASHSCOPE_API_KEY",
    ),
    Channel(
        key="siliconflow-vl",
        label="硅基流动 Qwen2.5-VL-72B",
        base_url="https://api.siliconflow.cn/v1/chat/completions",
        model="Qwen/Qwen2.5-VL-72B-Instruct",
        env_var="SILICONFLOW_API_KEY",
    ),
]


def load_env() -> dict[str, str]:
    """读 E:\\jobfeed\\.env（KEY=VALUE）。"""
    out: dict[str, str] = {}
    if not ENV_FILE.exists():
        return out
    for line in ENV_FILE.read_text(encoding="utf-8", errors="ignore").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        out[k.strip()] = v.strip().strip('"').strip("'")
    return out


# ── 打分 ─────────────────────────────────────────────────────────


def score_captcha(pred: str, truth: str) -> float:
    """
    验证码逐字符比对。

    站点本身校验不区分大小写，所以两边都 upper() 再比；
    长度不同按逐位对齐 + 长度惩罚。
    """
    p = "".join(ch for ch in pred.strip() if ch.isalnum()).upper()
    t = "".join(ch for ch in truth.strip() if ch.isalnum()).upper()
    if not t:
        return 0.0
    if not p:
        return 0.0
    if p == t:
        return 1.0
    same = sum(1 for a, b in zip(p, t) if a == b)
    return same / max(len(p), len(t))


def score_transcribe(pred: str, truth: str) -> float:
    """
    题图转写打分：字符级相似度。

    没有绝对正确答案时（简答/计算题的题干图），只能量「和真值有多接近」，
    绝对值意义有限，**横向比较**才是重点。
    """
    if not truth.strip():
        return 0.0
    return SequenceMatcher(None, pred.strip(), truth.strip()).ratio()


# ── 调用 ─────────────────────────────────────────────────────────


def call_openai_style(  # noqa: PLR0913
    channel: Channel,
    api_key: str,
    prompt: str,
    img_b64: str,
    mime: str = "image/png",
    timeout: int = 90,
) -> tuple[str, str]:
    """返回 (输出文本, 错误信息)。"""
    if channel.api_style == "zhipu":
        content = [
            {"type": "image_url", "image_url": {"url": img_b64}},
            {"type": "text", "text": prompt},
        ]
    else:
        content = [
            {"type": "text", "text": prompt},
            {"type": "image_url", "image_url": {"url": f"data:{mime};base64,{img_b64}"}},
        ]
    body = {
        "model": channel.model,
        "messages": [{"role": "user", "content": content}],
        "max_tokens": channel.max_tokens,
        "temperature": 0.0,
    }
    data = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(
        channel.base_url,
        data=data,
        headers={
            "Authorization": f"Bearer {api_key}",
            "Content-Type": "application/json",
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            obj = json.loads(r.read().decode("utf-8"))
        msg = obj["choices"][0]["message"]
        text = msg.get("content") or ""
        if not text.strip():
            # 2026-12-07 实测：sensenova-lite 这类带思考的模型会把内容写进
            # `reasoning` 字段，`content` 为空。原解析直接 KeyError: 'content'
            # —— 这就是「视觉链偶发取不到结果」的一类真实根因。
            text = msg.get("reasoning") or ""
            if text.strip():
                return text, "WARN_CONTENT_EMPTY(用了 reasoning 字段)"
        return text, ""
    except urllib.error.HTTPError as e:
        detail = e.read().decode("utf-8", errors="ignore")[:200]
        return "", f"HTTP {e.code}: {detail}"
    except Exception as e:  # noqa: BLE001
        return "", f"{type(e).__name__}: {e}"


# ── 主流程 ────────────────────────────────────────────────────────


def load_manifest() -> list[dict]:
    if not MANIFEST.exists():
        return []
    return json.loads(MANIFEST.read_text(encoding="utf-8"))


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", help="只跑指定通道 key（逗号分隔）")
    ap.add_argument("--list", action="store_true", help="列出通道与样本后退出")
    ap.add_argument("--delay", type=float, default=1.0, help="样本间隔秒数（避免限流）")
    args = ap.parse_args()

    env = load_env()
    samples = load_manifest()

    if args.list:
        print("通道：")
        for c in CHANNELS:
            has = bool(env.get(c.env_var))
            print(f"  {c.key:18} {c.label:36} key={'有' if has else '缺'}")
        print(f"\n样本：{len(samples)} 条（{MANIFEST}）")
        for s in samples:
            print(f"  {s['name']:20} kind={s['kind']:12} truth={s.get('truth', '')[:40]!r}")
        return 0

    if not samples:
        print(f"没有样本。请建 {MANIFEST} 并在 {SAMPLE_DIR} 放图。")
        return 1

    only = set(args.only.split(",")) if args.only else None
    todo = [c for c in CHANNELS if (only is None or c.key in only)]
    if only:
        unknown = only - {c.key for c in CHANNELS}
        if unknown:
            print(f"未知通道：{', '.join(sorted(unknown))}")
            return 1

    results: list[dict] = []
    for ch in todo:
        key = env.get(ch.env_var, "")
        if not key:
            print(f"[跳过] {ch.key}：{ch.env_var} 未配置")
            continue
        print(f"\n=== {ch.key} ({ch.model}) ===")
        for s in samples:
            img_path = SAMPLE_DIR / f"{s['name']}.png"
            if not img_path.exists():
                print(f"  [缺图] {s['name']}")
                continue
            b64 = base64.b64encode(img_path.read_bytes()).decode("ascii")
            t0 = time.time()
            out, err = call_openai_style(ch, key, s.get("prompt", ""), b64)
            ms = int((time.time() - t0) * 1000)
            truth = s.get("truth", "")
            if err:
                print(f"  {s['name']:18} ERROR {err}")
                results.append(
                    {"channel": ch.key, "sample": s["name"], "ok": False,
                     "err": err, "ms": ms, "score": 0.0}
                )
            else:
                sc = (
                    score_captcha(out, truth)
                    if s["kind"] == "captcha"
                    else score_transcribe(out, truth)
                )
                print(f"  {s['name']:18} {ms:6}ms  score={sc:.2f}  out={out[:60]!r}")
                results.append(
                    {"channel": ch.key, "sample": s["name"], "ok": True,
                     "ms": ms, "score": sc, "out": out[:400], "truth": truth}
                )
            time.sleep(args.delay)

    # ── 汇总表 ──
    print("\n" + "=" * 78)
    print(f"{'通道':22} {'样本数':>6} {'成功':>5} {'平均分':>8} {'平均耗时':>10}")
    print("-" * 78)
    for ch in todo:
        rs = [r for r in results if r["channel"] == ch.key]
        if not rs:
            continue
        oks = [r for r in rs if r["ok"]]
        avg = sum(r["score"] for r in oks) / len(oks) if oks else 0.0
        ms = int(sum(r["ms"] for r in oks) / len(oks)) if oks else 0
        print(f"{ch.key:22} {len(rs):>6} {len(oks):>5} {avg:>8.2f} {ms:>9}ms")

    OUT_DIR.mkdir(parents=True, exist_ok=True)
    out_file = OUT_DIR / "last_run.json"
    payload = {
        "at": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
        "sample_count": len(samples),
        "results": results,
    }
    out_file.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\n明细已写 {out_file}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
