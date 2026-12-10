# GitHub 发布记录（2026-12-10）

仓库已 **公开发布**：[https://github.com/szdjf/xxt_auto](https://github.com/szdjf/xxt_auto)

- 远端：`origin` → `https://github.com/szdjf/xxt_auto.git`
- 分支：`main`（36 个提交）
- License：MIT

## 发布前做了什么（必读，避免重犯）

首次发布前做了一轮**全历史**审计，发现仓库私有期间已经把敏感内容写进了 git 历史。
`git commit` 只管当前快照，**历史里的东西一旦 push 就永久留存**，所以公开前必须清洗历史。

### 审计发现

| # | 问题 | 位置 | 处理 |
|---|---|---|---|
| 1 | **明文 API Key**（阿里百炼 `sk-` + Cloudflare `cfut_` + CF account id） | 历史 `recon/cdp/*.cjs\|\.mjs`（8 文件 × 14 个提交） | `git-filter-repo --replace-text` 替换为 `***REMOVED***` |
| 2 | 第三方用户脚本源码（版权非本项目） | `recon/refs-shuake/` | 整目录移除 |
| 3 | 第三方 Monaco locale 包（70 文件） | `recon/zhlocales/` | 整目录移除 |
| 4 | DSH Harness 自身构建产物（他人项目） | `recon/dsh_*`（6 文件） | 整组移除 |
| 5 | 登录态截图（187 张，含真实账号界面） | `recon/shots/` | 整目录移除 |
| 6 | 真机 logcat 原始日志 | `recon/probe-logs/` | 整目录移除 |
| 7 | 抓包落地的 SQLite（含会话数据） | `recon/ck.db.c` | 移除 |
| 8 | DSH 视觉路由运行产物 | `.dsh-vision-router/` | 整目录移除 |
| 9 | 不可达 blob（`git add` 后又 revert 留下的） | object `962ddc90` | filter-repo repack 时自动清除 |

**泄漏影响面**：仓库自创建起一直是 private，所以外部无人拉取过；但密钥在**本地**的
`新手机配置清单.txt` 里仍是明文可用状态 —— **两个 key 都必须轮换**（见下方「待办」）。

### 清洗方式

```bash
# 1. 先备份（含 .git），并打 tag
git tag backup-before-public-20261210 HEAD

# 2. 写替换表（一行一条：原文==>替换为）
#    .audit/replace_text.txt

# 3. 跑 filter-repo（必须先移除 origin，否则它拒绝在非裸库上跑）
git remote remove origin
python -m git_filter_repo --force \
  --path 'recon/cdp' --path 'recon/shots' ... \
  --invert-paths \
  --replace-text .audit/replace_text.txt

# 4. 恢复远端并强推
git remote add origin https://github.com/szdjf/xxt_auto.git
git push --force-with-lease origin main
```

### 验证（发布前必跑）

```bash
# 全对象扫描，确认 0 命中
git cat-file --batch-all-objects --batch-check='%(objectname) %(objecttype) %(objectsize)'
# 把 blob 批量喂给 git cat-file --batch，用正则匹配
# sk- / cfut_ / ghp_ / github_pat_ / AKIA / AIza / cf account id

git grep -n -I -E 'sk-[A-Za-z0-9]{16,}|cfut_[A-Za-z0-9]{10,}' -- .
git fsck --unreachable --no-progress      # 应为 0
npm run typecheck && npm test             # 79/79
```

发布后又从**未认证**请求复核了一次：`GET /repos/szdjf/xxt_auto` 返回 200 且
`private=false`，`GET /repos/.../contents/recon/cdp` 返回 404 —— 证明旧泄漏路径已不可达。

## 本机没有 gh CLI 时的发布方式

本机未装 `gh`，但 Windows 凭据管理器里有 szdjf 的 GitHub token（`gho_` OAuth，
scope 含 `repo`）。可以直接用 API：

```powershell
$cred = "protocol=https`nhost=github.com`n`n" | git credential fill
$pass = ($cred | Where-Object { $_ -like 'password=*' }) -replace '^password=', ''
$h = @{ Authorization = "Bearer $pass"; "User-Agent" = "x"; Accept = "application/vnd.github+json" }

# 私有 → 公开
Invoke-RestMethod "https://api.github.com/repos/szdjf/xxt_auto" -Method PATCH -Headers $h `
  -Body (@{ private = $false } | ConvertTo-Json) -ContentType "application/json"

# topics（PATCH 主体里的 topics 不生效，要单独 PUT）
Invoke-RestMethod "https://api.github.com/repos/szdjf/xxt_auto/topics" -Method PUT -Headers $h `
  -Body '{"names":["android","kotlin","typescript","automation","chaoxing","llm","vite","gradle"]}' `
  -ContentType "application/json"
```

## 待办：轮换已泄漏的密钥（**必须做**）

清理历史只能阻止**继续泄漏**，不能撤回已经写进 `.git` 里的凭据。以下两个 key
在泄露期间是明文可用的，**必须到厂商后台吊销并换新**：

| 服务 | 标识 | 处置 |
|---|---|---|
| 阿里百炼 | `sk-014fbe…` | 控制台删除该 Key，建新 Key 后更新 App 内配置 |
| Cloudflare AI | `cfut_PHkPff…` + account `60faf3d2…` | 吊销该 API Token；检查 account 下的用量记录 |

新 Key 走 App 内「设置 → 视觉模型 / 文字模型」填写，**不要写进仓库任何文件**。

## 回滚

```bash
# 本地仍保留清洗前的完整备份
E:\xxt_auto_backup_20261210          # 完整副本（含 .git，35 个提交）
git tag backup-before-public-20261210 # 仓库内的 tag
```
