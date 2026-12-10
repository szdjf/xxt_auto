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

## 教程视频的密钥打码（2026-12-10 追加）

视频托管在 [Releases v4.1.10](https://github.com/szdjf/xxt_auto/releases/tag/v4.1.10)，
README 里用 `<details>` 折叠 + `<img>` 标签嵌入。

### 为什么要打码

原视频（2026-12-03/04 录制）在「设置 → 视觉模型」页有一段**点了「显示」按钮**的画面，
API Key 明文出现在屏幕上。文档里原写「Key 全程打码」，与实际不符。

实测检出**两个不同的明文 Key**：

| Key 前缀 | 出现位置 | 状态 |
|---|---|---|
| `ih25DK…` | 商汤日日新控制台 | 401 已失效 |
| `sk-ws-H…` | App 设置页输入框 | 401 已失效 |

> ⚠️ 这里**刻意只写前缀**。完整 Key 一旦写进任何进版本库的文件，就是新的泄漏点
> —— 本次就是因为在文档里写了完整 Key 而不得不返工（当时还没 push，尚未公开）。
> 完整值只留在本地审计脚本里。

两者均已吊销失效，但**明文 Key 出现在视频里这件事本身**仍构成泄漏（失效 Key 可能被
重新启用，且暴露了账号归属），所以必须打码。

### 怎么打的

打码用的是 **pixelize（像素化）+ boxblur**，作用在 API Key 输入框文本行那一
（1080x1920 坐标系下 `x=135, y=868, w=700, h=52`）：

```bash
ffmpeg -i 原视频.mp4 -filter_complex \
  "[0:v]split=2[bg][fg]; \
   [fg]crop=700:52:135:868,pixelize=w=26:h=6,boxblur=luma_radius=8:luma_power=2:chroma_radius=6:chroma_power=2[px]; \
   [bg][px]overlay=135:868[v]" \
  -map "[v]" -map 0:a -c:v libx264 -crf 21 -pix_fmt yuv420p -c:a aac -b:a 128k -movflags +faststart 输出.mp4
```

> 坑：`boxblur` 的 `chroma_radius` 上限是 13，写 14 会报 `Invalid chroma_param radius value`。
> 坑：`pixelize` 是不可逆的，比 `boxblur` 更适合打码——单纯模糊仍可能被人眼辨认出字形。

### 坑：变帧率视频会丢帧

`小嫂嫂助手-API-Key获取教程.mp4` 是 **VFR 变帧率**（9.56 fps / 670 帧），直接套
filter 链输出会变成 68 帧（丢 90%）。必须在链首加 `fps=16` 归一成恒定帧率：

```bash
-filter_complex "[0:v]fps=16,split=2[bg][fg];..."
```

打完校验：原 670 帧 → 输出 1121 帧（= 70s × 16fps），时长一致。

### 怎么验证打干净了

不能只靠肉眼看抽帧。用**结构检测**：把 Key 输入框文本行切出来，统计「暗色竖直连续
段 ≥ 11px」的列数——打码后的点是矮的（0~5px），明文字母是有升降部的（≥11px）。

```python
strip = frame[Y0:Y1, X0:X1]          # Y0=860, Y1=928, X0=130, X1=850
dark = strip < 110
tall_cols = 计数(dark 中竖直连续 >= 11px 的列)
```

实测结果：

| 视频 | 打码前 max tall_cols | 打码后 max tall_cols |
|---|---|---|
| 完整教程（t=160 那帧） | 86 | **0**（ink 0.094 → 0.000） |
| API-Key 教程（t=59 那帧） | 87 | **0** |

> 注意：`tall_cols` 在别处也会偏高（比如 SenseNova 控制台页、Base URL 标签、
> 「请妥善保存您的 API Key」提示文字），**必须逐个放大人工确认**，不能只看数字。
> 控制台里的 `sk-6••••••aOW9` 是**服务端自带的部分打码**，不可还原，不算泄漏。

### 交付物

| Release 资产 | 时长 | 说明 |
|---|---|---|
| `xxt-auto-full-tutorial.mp4` | 2:52 | 完整教程（打码版） |
| `xxt-auto-usage-tutorial.mp4` | 1:41 | 使用教程（本就干净，未改动） |
| `xxt-auto-apikey-tutorial.mp4` | 1:11 | API-Key 获取教程（打码版） |

> 坑：Release 资产名用中文会被 GitHub 截断（`xxt-auto-完整教程.mp4` → `xxt-auto-.mp4`），
> 下载 URL 直接失效。**资产名一律用 ASCII**，中文名只写进 Release 说明里。

## 回滚

```bash
# 本地仍保留清洗前的完整备份
E:\xxt_auto_backup_20261210          # 完整副本（含 .git，35 个提交）
git tag backup-before-public-20261210 # 仓库内的 tag
```
