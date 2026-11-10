# 小嫂嫂助手 · 视觉评审报告


# 【总览页】

## 1. 视觉问题（按严重度排序，最多5条）

1. 「有空题 5 份」按钮独占一行且右对齐，左侧大段空白，工具区变成两行错落布局，阅读流断裂 -> 并入 Chip 同一行横向滚动：`Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp))`；样式与选中 Chip 统一为 tonal 填充（containerColor `0xFFFCE0E8`、文字 `0xFFC2185B`、去描边），emoji 换 `Icons.Rounded.PushPin` 保持图标风格一致；若必须独立成行，改 `Arrangement.Start` 贴齐 Chip 左起始线。

2. 「交后可改」绿色描边徽标与主色 #E8547C 直接撞色，且在每张卡片上重复出现，是对粉色系气质破坏面最大的一处 -> 全部收敛到主色 tonal 色板：「未提交」（主状态）改 Filled：containerColor `0xFFE8547C` + 白字，让可操作状态最重；「交后可改」（中性状态）改浅描边：`BorderStroke(1.dp, Color(0xFFF0D5DE))` + 文字 `0xFFAD1457`；本页没有成功语义，绿色不该出现。

3. 时间格式同页两套标准：统计卡「5天21小时」、卡片「剩余326小时22分钟」，326 小时还需心算换算成 13 天 -> 统一规则：≥48h 显示「X天X小时」、24~48h 显示「1天X小时」、<24h 显示「X小时X分钟」；<24h 的条目文字改 `Color(0xFFE8547C)` + `FontWeight.Bold` 制造紧迫感，其余保持 12.sp、`0xFF9E9E9E`。

4. 课程分组标题「《Linux操...》」约 5 个字就被省略，课程名信息基本丢光；「《应用回归分析》」标题下方无任何卡片直接接刷新按钮，看起来像空分组 -> 标题给满行宽：`Modifier.weight(1f)` + `maxLines = 1` + `TextOverflow.Ellipsis`、13.sp、`0xFFAD1457`；分组头改用 `LazyColumn` 的 `stickyHeader`，或保证头后至少露出 1 张卡片再截断，杜绝悬空分组头。

5. 顶部 28sp 大标题「总览」与 Tab 首项「总览」同名重复，纵向浪费约 56dp -> 删掉大标题，TabRow 直接上提贴状态栏；Tab 高 48dp、文字 14.sp、选中指示器 3dp 圆角短条 `0xFFE8547C`，首屏可多露出约一张卡片。

## 2. 加分项（最多3条）

1. 统计卡视觉锚点明确：「7」与两侧文字约 40sp/16sp 的强字号对比一眼抓人，右侧看板娘圆头像精准贴合萝莉风定位，是全页唯一记忆点，方向正确。
2. Chip 选中态规范：浅粉填充 + 深粉字的 tonal 方案符合 M3 FilterChip 范式，选中/未选中主次清晰。
3. 卡片字重梯度稳定：标题 16sp Bold / 辅助信息 12sp Grey 的层级在多张卡片间保持一致，圆角统一（约 16dp），扫读顺畅。

## 3. 如果只能改1件事

改第 2 条——把绿色徽标、红色描边全部收敛到 #E8547C 派生的 tonal 色板。它在每张卡片上重复出现，是对"粉色可爱系"气质破坏面最大、修复成本最低（纯换色值、不动任何布局）的一处。


# 【确认页】

## 1. 视觉问题（按严重度排序，最多5条）

1. 顶部大标题「确认」+ Tab「确认」+ 正文「确认答案」三层标题在首屏约 250dp 内堆叠，三块粗黑字互相打架，还挤压内容区 -> 删除顶部大标题（Tab 已承担定位），只留「确认答案」作唯一 H1：`style = MaterialTheme.typography.headlineSmall`（24sp, Bold），与 Tab 区间距 20dp，与说明文字间距 12dp，整体内容上移约 60dp。

2. 「返回」孤零零右对齐在右下角，距系统导航栏目测 <12dp，触控热区不足 48dp，且与整页「全宽+左对齐」栅格断裂，像误植元素 -> 移到主按钮正下方居中：`TextButton` + `Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)`，与按钮间距 12dp，文字用 `labelLarge` + `color = MaterialTheme.colorScheme.primary`。

3. 「确认答案」右侧小插画仅约 40dp，细节糊成色块，顶部几乎贴着 Tab 分割线，且与中央大插画是同一角色，一屏重复出现 -> 放大至 56–64dp，所在 Row 设 `verticalAlignment = Alignment.CenterVertically`，距 Tab 分割线 ≥12dp；或直接移除（空态大插画已承担吉祥物露出）。

4. 置灰按钮灰底灰字发糊（目测对比度 <2:1），「(0/0)」与「保存答案」同字重，读起来一团灰 -> 校验是否被自定义灰覆盖，统一回 M3 禁用 token：`containerColor = onSurface.copy(alpha = 0.12f)`、`contentColor = onSurface.copy(alpha = 0.38f)`；「(0/0)」用 `buildAnnotatedString` 加 `SpanStyle(fontSize = 14.sp)` 弱化。

5. 说明文字首段带全角缩进、第二段顶格，不统一；⚠️ 用系统 emoji，亮黄色与粉色系冲突、各机型渲染不一致、基线与文字不齐 -> 全文顶格；⚠️ 用 `InlineTextContent` 替换为 `Icons.Outlined.WarningAmber`（material-icons-extended），`tint = Color(0xFFF9A825)`，尺寸 16sp。

## 2. 加分项（做得好的地方，最多3条）

1. 空状态情绪化设计到位：大插画 + 粉色圆角底卡（带星光细节）+ 一行灰字，远好于纯文字空态，完全贴合产品气质。
2. 色彩收敛干净：Tab 选中态、指示条、返回、按钮文字全部统一在 #E8547C，背景 #FFF7F8 与白色插画底卡层次分明，无杂色。
3. 底部主按钮全宽 + 56dp + 全圆角，拇指热区友好；说明文字用灰色二级字与黑色标题拉开层级。

## 3. 如果只能改1件事，改哪件

删掉顶部重复的「确认」大标题。一个动作同时消除三层标题噪音、释放约 60dp 垂直空间、让空状态插画在屏内更居中，投入产出比最高。


# 【刷课页】

## 1. 视觉问题（按严重度排序，最多5条）

- 内容全部挤在上半屏，按钮下方近 40% 屏幕纯空白，页面重心明显上浮 -> 用 `Column` + `Spacer(Modifier.weight(1f))` 重新分配：说明文字贴 Tab 下，插画落在屏幕视觉中心（约 45% 高度处），按钮沉底：`Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 24.dp)`，插画与按钮之间固定 `Arrangement.spacedBy(32.dp)`。

- 状态栏、底部导航栏是白色，与页面 `#FFF7F8` 背景出现上下两条明显断层 -> `enableEdgeToEdge()` + `WindowCompat.setDecorFitsSystemWindows(window, false)`，状态栏/导航栏背景设为 `Color(0xFFFFF7F8)`（或透明），内容区加 `Modifier.statusBarsPadding()`。

- 插画底部是硬切直边（裙摆处被截断），且距按钮仅约 16dp，显得局促 -> 换完整透明背景 PNG，`ContentScale.Fit`，`Modifier.fillMaxWidth().heightIn(max = 320.dp)`；若必须裁切，在图底部叠 60dp 高 `Brush.verticalGradient(Color.Transparent → Color(0xFFFFF7F8))` 做过渡。

- 左上黑色大标题「刷课」与选中 Tab「刷课」完全重复，纯黑（目测 #1A1A1A）在粉色系里很突兀，还吃掉约 64dp 首屏高度 -> 直接删除该标题（Tab 已承担定位）；若保留，改为 20sp、`color = Color(0xFF3A3A3A)`、字重 `FontWeight.Medium`。

- 说明文字是灰色（目测 #8A8A8A）裸文本浮在背景上，字号仅约 12–13sp，对比度弱、无视觉归属 -> 容器化：`Surface(color = Color(0xFFFDE4EC), shape = RoundedCornerShape(12.dp))`，内部 `Row` 前加 16dp `Icons.Outlined.Info`（tint `#E8547C`），文字 13sp、颜色 `#8A4A5F`、`lineHeight = 18.sp`，容器 `padding(horizontal = 14.dp, vertical = 10.dp)`。

## 2. 加分项（做得好的地方，最多3条）

- 主按钮为满宽胶囊形（`CircleShape`）、约 64dp 高点击区、白字加粗，`#E8547C` 主色纯正，可爱风与可操作性兼顾。
- Tab 选中态反馈清晰：主色文字 + 同色下划线指示器，层级明确，与整体色调统一。
- 插画选型与点缀（猫耳女仆 + 爪印）和 `#FFF7F8` 背景色调融合度高，整页氛围统一、无违和元素。

## 3. 如果只能改1件事，改哪件

重新分配垂直空间：插画推到视觉中心、按钮沉底（`navigationBarsPadding()` + 底部 24dp）。一处改动同时解决「上挤下空」和「按钮贴边悬浮」，整页重心立刻稳。


# 【设置页】

## 1. 视觉问题（按严重度排序，最多5条）

1. **绿色登录卡（浅绿底+绿字）是首屏最大色块，却完全脱离粉色主题；卡内「退出登录」还用粉色描边，破坏色+主色混在一张卡上** -> 卡改白底（`surfaceContainerLow`），标题左侧放 `Icon(Icons.Filled.CheckCircle, tint = Color(0xFF43A047), modifier = Modifier.size(20.dp))`，正文用 `onSurface`；「退出登录」改成 `TextButton`，`contentColor = MaterialTheme.colorScheme.error`，去掉粉色大描边按钮。

2. **下拉、输入框、次按钮全部用 #E8547C 1dp 描边，满屏粉边互相打架，层级被抹平** -> 静止态描边统一 `MaterialTheme.colorScheme.outlineVariant`（约 #EDD2DA），仅 `OutlinedTextFieldDefaults.colors(focusedBorderColor = colorScheme.primary)`；粉色描边只保留给主按钮和 Tab 选中态。

3. **两处说明文字（"OpenAI 兼容端点"、Key 存放说明）字号≈16sp、色深接近正文，信息噪音大，页面被字淹没** -> 统一改 `MaterialTheme.typography.bodySmall`（12sp / 行高16sp），`color = onSurfaceVariant`，与上方字段间距 6dp。

4. **圆角体系混乱：下拉和按钮是全圆角（stadium），输入框约24dp，卡片约24dp，三套半径并存** -> 定三级规范：卡片 `RoundedCornerShape(20.dp)`、输入框与下拉 `RoundedCornerShape(16.dp)`（下拉改用 `ExposedDropdownMenuBox` 套 `OutlinedTextField`，与下方字段视觉同族）、按钮维持 stadium。

5. **用系统 emoji（✅ ⚠️）充当图标，字形风格与 Material 组件不统一，不同机型渲染尺寸不一** -> 全部替换为 `Icons.Filled.CheckCircle` / `Icons.Filled.Warning`，`Modifier.size(18.dp)`，与文字间距 8dp，tint 分别用成功色与 `colorScheme.error`。

## 2. 加分项（最多3条）

1. 整体气质在线：#FFF7F8 粉底 + 大圆角 + 约24dp 的分组留白，可爱系定位成立；Tab 选中态（粉色加粗+下划线）辨识清晰。
2. 按钮主次用对了：填充=主操作（测试连接）、描边=次操作，按钮高度 52dp+ 触控充足，双按钮行 2:1 宽度比也拉开了层级。
3. 状态卡置顶且整卡着色表达状态，首屏即知登录态；API Key 默认掩码、「显示」放在字段尾部，符合 M3 trailing 惯例。

## 3. 如果只能改1件事

改登录卡的绿色。它是首屏面积最大的色块，与整页粉色的冲突最刺眼：换成白卡 + 绿色 ✓ 图标点缀 + error 色的「退出登录」TextButton，首屏观感立刻统一到主题内。