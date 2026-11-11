# GitHub 推送预案（2026-11-11）

> 本机（szdjf）在当前网络下 **直连 github.com / api.github.com 均失败**（SSL 层被掐断，
> 本机也无可用代理端口）。本地仓库已就绪，网络通了以后**任选下面一种方式**推上去。

## 仓库现状

- 本地 git 已就绪：`main` 分支，4 个提交（基线 → UA镜像/闸门 → 编译修复 → 宿主切章）
- 建议建 **私有** 仓库（业务代码 + 学习通相关逻辑，不宜公开）

## 方式 A：装 GitHub CLI（推荐）

```powershell
winget install --id GitHub.cli -e
gh auth login          # 选 HTTPS，用浏览器登录
cd E:\xxt_auto
gh repo create xxt_auto --private --source . --push
```

## 方式 B：用已存的凭据（Windows 凭据管理器里有 szdjf 的 GitHub token）

先在 github.com 网页上手动建一个**空私有仓库** `xxt_auto`（不要加 README），
然后：

```bash
cd /e/xxt_auto
git remote add origin https://github.com/szdjf/xxt_auto.git
git push -u origin main
```

（push 时凭据管理器会自动带上 szdjf 的 token）

## 方式 C：开代理后用方式 A/B

本机 7890/7897/1080/10809/8888/2080 都探过，均无代理在跑。
开代理后记得给 git 配上：`git config --global http.proxy http://127.0.0.1:<端口>`

## 回滚

```bash
git log --oneline          # 找基线
git reset --hard 2cec55b   # 回到改动前的 v3.0.0 原始状态
```
