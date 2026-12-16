# -*- coding: utf-8 -*-
"""列出商汤 / 智谱账号下可见的模型（只打印模型名，不打印任何 Key）。"""
import json
import urllib.request
from pathlib import Path


def load_env() -> dict[str, str]:
    out: dict[str, str] = {}
    for p in (Path(r"E:\jobdeck\.env"), Path(r"E:\jobfeed\.env")):
        if p.exists():
            for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
                line = line.strip()
                if line and not line.startswith("#") and "=" in line:
                    k, v = line.split("=", 1)
                    out.setdefault(k.strip(), v.strip())
    return out


env = load_env()

TARGETS = [
    ("sensenova", "https://token.sensenova.cn/v1/models", "SENSENOVA_API_KEY"),
    ("zhipu", "https://open.bigmodel.cn/api/paas/v4/models", "GLM_API_KEY"),
]

for name, url, env_var in TARGETS:
    key = env.get(env_var, "")
    if not key:
        print(f"=== {name}: 无 key，跳过")
        continue
    req = urllib.request.Request(
        url, headers={"Authorization": f"Bearer {key}", "Accept": "application/json"}
    )
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            data = json.loads(r.read().decode("utf-8"))
        ids = [m.get("id", "") for m in data.get("data", [])]
        print(f"=== {name}: {len(ids)} 个模型")
        for i in sorted(ids):
            print("   ", i)
    except Exception as e:
        print(f"=== {name}: 请求失败 {e}")
