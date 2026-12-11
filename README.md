# 小嫂嫂助手 · xxt_auto

超星学习通（chaoxing）作业 / 刷课自动化助手。**Android 原生壳 + TypeScript 注入脚本**双端架构：原生壳负责登录与界面，注入脚本负责页面内采集与作答。

> ⚠️ **免责声明**：本项目仅用于技术学习与自动化研究。请遵守目标站点的服务条款，使用自己的账号，并对使用后果负责。

---

## 📹 视频教程

> 视频托管在 [Releases v4.1.10](https://github.com/szdjf/xxt_auto/releases/tag/v4.1.10)（点击展开）

<details>
<summary><b>▶️ 点击展开播放：完整教程（2 分 52 秒）</b></summary>

[![完整教程](https://github.com/szdjf/xxt_auto/releases/download/v4.1.10/xxt-auto-full-tutorial.mp4)](https://github.com/szdjf/xxt_auto/releases/download/v4.1.10/xxt-auto-full-tutorial.mp4)

**直接下载**：[xxt-auto-full-tutorial.mp4](https://github.com/szdjf/xxt_auto/releases/download/v4.1.10/xxt-auto-full-tutorial.mp4)

</details>

<details>
<summary><b>▶️ 点击展开播放：使用教程（1 分 41 秒）</b></summary>

[![使用教程](https://github.com/szdjf/xxt_auto/releases/download/v4.1.10/xxt-auto-usage-tutorial.mp4)](https://github.com/szdjf/xxt_auto/releases/download/v4.1.10/xxt-auto-usage-tutorial.mp4)

**直接下载**：[xxt-auto-usage-tutorial.mp4](https://github.com/szdjf/xxt_auto/releases/download/v4.1.10/xxt-auto-usage-tutorial.mp4)

</details>

<details>
<summary><b>▶️ 点击展开播放：API-Key 获取教程（1 分 11 秒）</b></summary>

[![API-Key 获取教程](https://github.com/szdjf/xxt_auto/releases/download/v4.1.10/xxt-auto-apikey-tutorial.mp4)](https://github.com/szdjf/xxt_auto/releases/download/v4.1.10/xxt-auto-apikey-tutorial.mp4)

**直接下载**：[xxt-auto-apikey-tutorial.mp4](https://github.com/szdjf/xxt_auto/releases/download/v4.1.10/xxt-auto-apikey-tutorial.mp4)

</details>

### 视频讲了什么

| 视频 | 内容 |
|---|---|
| 使用教程 | 登录 → 作业总览 → 刷课全流程（拉课 / 倍速 / 章节切换） |
| API-Key 获取教程 | 商汤日日新免费 Key 的获取与配置（Key 全程打码） |
| 完整教程 | 上面两段合并版 |

> 💡 视频中的 API Key **已全部像素化打码**（不可逆处理）。教程演示用的是商汤日日新的免费额度，
> 请自行到 [sensenova.cn](https://sensenova.cn) 注册获取，不要使用任何第三方 Key。

---

## 项目结构

```
.
├── android/                  # Android 原生壳（Kotlin + Jetpack Compose）
│   └── app/src/main/java/top/xxtauto/app/
│       ├── app/              # 全局状态、过期存储、密钥备份
│       ├── llm/              # LLM 客户端 / 多厂商路由 / 答题求解
│       ├── login/            # 登录、页面解析、敏感字段脱敏
│       ├── net/              # 简易 HTTP 客户端、请求节奏闸门
│       ├── queue/            # 任务队列（含「确认闸门」）
│       ├── scan/             # 试卷采集与本地缓存
│       ├── shuake/           # 刷课状态机 + 保活服务
│       ├── ui/               # Compose 界面（总览/预览/答题/刷课/设置）
│       └── web/              # WebView 外壳与 JS 桥
├── src/                      # 注入脚本（TypeScript → Tampermonkey user.js）
│   ├── main.ts               # 入口：只读探测 + 命令注册
│   ├── core/                 # 状态容器、题型分流
│   ├── platform/bridge.ts    # 宿主 ⇄ 注入脚本 的本地 JS 桥
│   └── adapters/chaoxing/    # 站点适配层（探测/试卷/答题/提交/刷课）
├── tests/                    # 注入脚本单测（node:test，79 个用例）
├── tools/                    # 视觉基线评测、CDP 调试脚本
├── recon/                    # 侦察产物（大部分不入库，见 .gitignore）
└── docs/                     # 需求文档 / 开发文档 / 视觉基线
```

## 技术栈

| 层 | 技术 |
|---|---|
| 注入脚本 | TypeScript 7 + Vite 8 + vite-plugin-monkey（输出 `.user.js`） |
| Android 壳 | Kotlin + Jetpack Compose（Material 3） |
| 测试 | `node --experimental-strip-types --test`（79 用例，零额外依赖） |
| 视觉链路 | 多厂商 LLM 路由（文本模型 + 视觉模型分离） |

## 核心能力

- **作业总览**：原生列表展示未交 / 已交 / 低分作业，支持「交后可改」作业自动转正式提交
- **AI 作答**：按题型构成分流（auto / manual），文本题与图片题走不同链路
- **图片题**：题干图 + 选项图整张发给视觉模型，转写式 prompt 降低 token 消耗
- **验证码**：图片验证码走视觉模型识别，含章节验证码自动重试
- **刷课**：拉课 → 剔空课 → 拉章节 → 视频播放 + 倍速（实测有效倍速显示）
- **确认闸门**：AI 答完必须**用户亲手确认**才提交，不做全自动代交
- **速率闸门**：请求节奏控制 + 反爬退避（30/60/120s 翻倍）
- **Key 备份**：Key 除了存 App 私有目录，再加密一份到 `Download/xxt_auto/keys.json`；留空口令同机自动恢复，填备份口令则换手机输同一口令也能恢复
- **App 内更新**：启动后台检查 GitHub 新版，有新版弹窗提示，点「立即更新」直接下载覆盖安装，不用卸载

## 开发

### 快速开始

```bash
# 注入脚本（产出 dist/xxt-auto.user.js，Tampermonkey 直接装）
npm install
npm run build

# Android 壳
cd android && ./gradlew assembleDebug     # 产物：app/build/outputs/apk/debug/
```

### 常用命令

```bash
npm install          # 安装依赖
npm run typecheck    # 类型检查
npm test             # 跑注入脚本测试（79 个用例）
npm run build        # 构建用户脚本 → dist/
npm run watch        # 监听重建
```

构建 Android 壳：

```bash
cd android
./gradlew assembleDebug          # 调试包
./gradlew assembleRelease        # 发布包（需自备签名 keystore，不入库）
```

## 实测状态

真机全链路实测（MI 8 / Android 10，App v4.1.10），完整报告见
[`docs/验收报告-2026-12-10.md`](docs/验收报告-2026-12-10.md)。

**v4.2.0（versionCode 52）更新**：Key 备份改 PBKDF2 口令加密（换手机凭口令恢复、留空同机自动恢复），新增 App 内更新（查 GitHub 新版弹窗一键下载覆盖）。编译通过、Kotlin 单测 100/100；口令派生已在 PC 侧互验证（同口令可解、错口令拒绝）。

| 能力 | 状态 | 实测证据 |
|---|---|---|
| 类型检查 / 单测 | ✅ | `tsc` 0 错；注入 79/79；Kotlin 100/100 |
| 构建 | ✅ | `xxt-auto.user.js` 94.4 KB；`app-debug.apk` 33.75 MB |
| 登录态 | ✅ | 设置页「✓ 学习通已登录」 |
| 文本 LLM | ✅ | 商汤 `sensenova-6.8-flash`，连接成功 4244ms |
| 视觉 LLM | ✅ | 混元视觉 `hy-vision-2.0-instruct`，连接成功 1747ms |
| 作业拉取 + 题型检测 | ✅ | 拉到 2 份未交作业，「已整卷解析：这是准确值」 |
| AI 作答 | ✅ | 真实客观题 **3/3 全对**，编码正确（单选/多选/判断） |
| 提交闸门 | ✅ | 无题时提交按钮置灰；已交作业会提示消耗重做次数 |
| 章节拉取 | ✅ | 5 章节 / 20% 进度；通知类课正确识别并跳过 |
| 倍速 + 自动刷课 | ✅ | 2x 生效、自动开关生效，实跑「已自动推进 2 节」 |
| 视频章节刷课 | ⚠️ | **未实测**——该账号当前无可刷视频章节（代码路径有单测覆盖） |
| 视觉转写准确率 | ⚠️ | 通道差异大，见报告 §四 |

> ⚠️ **视觉模型建议用 `sensenova-6.8-flash-lite` 或 `zhipu`**：
> 默认的 `sensenova` 在基准里 4 个样本只成功 1 个（429 限流 + reasoning 字段吞内容）。

## 架构约定

1. **只读优先**：注入脚本默认只读探测，不点击页面控件、不导航页面
2. **用户确认闸门**：任何写入（提交作业）必须经用户显式确认
3. **不伪造进度**：进度由播放器按真实播放时长自行上报，不调用进度打点接口
4. **凭证外置**：API Key 由用户在 App 内填写，本地加密存储，**不入库**
5. **适配层隔离**：所有站点相关逻辑收敛在 `src/adapters/chaoxing/`，core 层不感知站点细节

## 文档

- [`docs/需求文档.md`](docs/需求文档.md) — 功能需求、验收标准
- [`docs/开发文档.md`](docs/开发文档.md) — 实现细节、API 链路、踩坑记录
- [`docs/验收报告-2026-12-10.md`](docs/验收报告-2026-12-10.md) — 真机全链路实测报告
- [`docs/vision-baseline.md`](docs/vision-baseline.md) — 视觉模型准确率基线
- [`docs/github-push.md`](docs/github-push.md) — 发布记录：发布前审计了什么、历史怎么清洗的

## License

MIT，见 [LICENSE](LICENSE)。
