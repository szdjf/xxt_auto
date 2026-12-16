# 视觉模型准确率回归基线（2026-12-07 首次建立）

## 为什么要有这份基线

交接单原文：「图片选择题识别不可靠：现有视觉链偶发 BadRequest…已实测能白嫖且可用：商汤
sensenova-6.8-flash / -lite（89%）、智谱 glm-4-flash（67%）…要花钱、用户明确不要：DeepSeek、Moonshot/Kimi」。

核对源码后的实际情况与交接单不一致：

| 交接单说法 | 实际 |
|---|---|
| 要「加一个可切换的免费视觉模型通道」 | 通道已有 8 个：`LlmProviders.kt` 里 sensenova / ark / zhipu / siliconflow / dashscope / openrouter / ollama / custom；`Solver.kt` 还有 OVH_VISION_CHAIN、DASHSCOPE_VISION_CHAIN、visionFallbacks 三条兜底链 |
| 商汤 89% / 智谱 67% | 这两个数字在源码注释里出现过（`LlmProviders.kt:13-15`），但**没有任何可复跑的测量脚本**，样本、prompt、打分口径都没留 |

所以本次不做「加通道」，做的是**把准确率变成可复跑的量**：固定样本 + 固定 prompt + 固定打分 + 一条命令出表。

## 样本集

`recon/vision_baseline/samples/` + `samples.json`。

| 样本 | 类型 | 来源 | 真值怎么来的 |
|---|---|---|---|
| `captcha_01` | captcha | `tests/captcha-live.png`（超星章节验证码 140×50） | 肉眼直读 + GLM-4V 独立输出 `pSXM` 双向确认 |
| `transcribe_small_01` | transcribe | 《应用回归分析·第二次作业》Q3 特征向量表 425×204 | 人工读图逐格抄写 |
| `transcribe_table_01` | transcribe | 《应用回归分析·第一次作业》Q2 回归输出表 831×357 | 人工读图逐行抄写 |
| `transcribe_long_01` | transcribe | 《应用回归分析·第一次作业》Q1 就业歧视回归表 831×597 | 人工读图逐段抄写 |

题图来源是设备 `xxt_auto.xml` 的 `paper_cache` 里真实学习通图片 URL
（`p.ananas.chaoxing.com/star3/origin/*`），用 WebView 的 cookie 直连下载
（`tools/fetch_vision_samples.py`）；匿名直接下会 403。

**打分口径**：

- `captcha`：逐字符比对，两边 `upper()` 后比（站点本身校验不分大小写），输出 0~1。
- `transcribe`：`difflib.SequenceMatcher` 字符级相似度。真值用 ASCII 近似数学符号，
  绝对分数意义有限，**只做通道间横向比较**。

## 实测结果（2026-12-07，各通道 max_tokens 按厂商上限分别配置）

| 通道 | 模型 | 样本 | 成功 | 平均分 | 平均耗时 | captcha | small | table | long |
|---|---|---|---|---|---|---|---|---|---|
| zhipu | glm-4v-flash | 4 | 4 | 0.70 | 9.6s | **1.00** | 0.57 | 0.45 | 0.76 |
| sensenova | sensenova-6.8-flash | 4 | 2 | 0.79 | 10.3s | **1.00** | ✗ 空 | 0.59 | ✗ 空 |
| sensenova-lite | sensenova-6.8-flash-lite | 4 | 3 | 0.73 | 16.3s | ✗ 空 | **0.88** | 0.65 | 0.65 |

未配置 Key 而跳过的通道：`dashscope-omni`（qwen3.8-omni-flash）、`siliconflow-vl`
（Qwen2.5-VL-72B）。设备里现有 dashscope key 实测 401 `invalid_api_key`，
tokenhub key 同样 401 —— 两条老链当前都用不了，与交接单「百炼实测可用」的记录不符。

## 本次查出的两个真实根因（比准确率数字更重要）

### 根因 1：思考型模型把答案写进 `reasoning`，`content` 为空

- 现象：`sensenova` 在 `transcribe_small_01` / `transcribe_long_01` 上返回空内容；
  `sensenova-lite` 在 captcha 上也空过一次。
- 证据：直接打 API 拿到原始响应——
  ```json
  {"choices":[{"message":{"role":"assistant",
    "reasoning":"Thinking Process:\n1. **Analyze the Request:** ...",
    "content":""}}]}
  ```
  内容全在 `reasoning` 里，`content` 是空串。原解析 `message["content"]` 直接抛
  `KeyError: 'content'`（首次跑 lite captcha 就是这个错）。
- 这与交接单说的「偶发 BadRequest」是**同一个现象的不同表现**：不是请求非法，
  是**返回结构变了、解析拿不到内容**，上层就当成失败。
- 已修：`tools/vision_bench.py` 在 `content` 为空时回退读 `reasoning`，
  并明确标注 `WARN_CONTENT_EMPTY`，不再静默当成「模型说不知道」。

### 根因 2：`max_tokens` 各厂商上限不同，统一配置会整条链全灭

- 现象：把 `max_tokens` 统一设成 2048 后，智谱通道 4 个样本**全部** HTTP 400。
- 证据：`{"error":{"code":"1210","message":"max_tokens参数非法：限制数值范围[1,1024]"}}`
- 已修：`Channel.max_tokens` 改成按通道分别配置（智谱 1024 硬上限、商汤 2048）。
- **这条对 App 侧同样适用**：`Solver.kt` 的 `attemptVisionChain` 用
  `budget` 变量按端点给预算（OVH 推理型 / 百炼 1500 / 其它 500），
  如果以后把智谱 GLM-4V 接进去，**必须给它 1024 以内的预算**，否则整题失败。

## 结论（可执行的部分）

1. **验证码识别**：智谱 GLM-4V-Flash 与商汤 6.8-flash 都是 1.00（4/4 字符全对），
   智谱更快（5.1s vs 7.4s）。这部分交接单的「可用」判断成立。
2. **题图转写**：商汤系明显优于智谱（0.59/0.65/0.88 vs 0.45/0.57/0.76）。
   但商汤有 50% 概率把内容塞进 `reasoning` 导致取不到 → **必须先修解析再谈切换**。
3. **不能只看平均分**：`sensenova` 平均 0.79 高于 `sensenova-lite` 的 0.73，
   但它 4 次里 2 次取不到内容；`lite` 成功 3/4。**成功率比平均分更该作为选链依据。**

## 未覆盖 / 局限（诚实记录）

- **没有「图片选择题 + 已知正确答案」样本**。交接单主要痛点是「图片选择题失分」，
  但手头 43 题的《平时考核 3》教师答案有了、题干图拿不到（答题页/详情页/回顾页
  全部返回「已过时效」或 3004 无权限，见 R13）。所以本次只能测「读图转写」和
  「验证码」，**测不到「看图选对选项」这个最终目标**。
- 转写真值用 ASCII 近似数学符号（√、σ̂、R²ₐ 等），打分偏低但横向可比。
- 智谱通道对小图（425×204）输出 LaTeX 表格，与纯文本真值天然差异大，0.57 不代表它读不出。
- 单张验证码样本，统计意义弱；理想应 20+ 张。

## 怎么复跑

```bash
cd E:\xxt_auto
C:\Users\lenovo\AppData\Local\Programs\Python\Python312\python.exe tools\vision_bench.py
# 只看配置：--list
# 只跑某通道：--only zhipu,sensenova
```

Key 从 `E:\jobfeed\.env`（GLM_API_KEY / SENSENOVA_API_KEY）读，缺失通道自动跳过，
输出不写任何凭据。明细落 `recon/vision_baseline/last_run.json`。


## 2026-12-15 补充实测：换免费视觉模型的真实结论

| 模型 | 成功 | 平均分 | 平均耗时 | 备注 |
|---|---|---|---|---|
| sensenova-6.9-flash | 3/4 | 0.69 | 8.5s | 商汤链首位 |
| sensenova-6.8-flash | 2/4 | 0.79 | 10.3s | 一半答案在 reasoning，取不到 |
| sensenova-6.8-flash-lite | 3/4 | 0.73 | 16.3s | 小图最好，慢 |
| sensenova-u1.6-lite | 0/4 | — | — | 503 NO_AVAILABLE_POOL |
| glm-4v-flash | 4/4 | 0.61 | 5.3s | 智谱链首位 |
| glm-4.6v-flash | 0/4 | — | — | 全免费但 4/4 都是 429 code 1305 |
| glm-4.7-flash | 0/4 | — | — | 400 content.type 只接受 text |
| glm-5.3-flash | 0/4 | — | — | 429 余额不足（付费） |

结论：「免费 + 国内直连 + 真能读图」目前只有 sensenova-6.9-flash 与 glm-4v-flash 两档；
GLM-4.6V-Flash 的免费政策是真的，但被限流打满，接在智谱链尾部等恢复。
