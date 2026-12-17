# 错题本

个人错题本 Android 应用（Kotlin + Jetpack Compose，Butter Hatch 视觉风格，见 `DESIGN.md`）。

- 错题：拍照/相册/文字/分享截图，学科、错因、错解、正确答案、笔记、标签、知识点；每题一块 3:4 图版。
- 录题流程（0.2.0）：拍（或相册多选、从别的应用分享单张/多张图片）→ 自写 Compose 裁剪（拖角、90° 旋转）→ ML Kit 中文本地识字（模型打包在 APK 内，离线，不依赖 Play 服务）自动填进对应栏 → 一行错因芯片 → 保存。
- 一题多图：题干 / 我的解法 / 标准解答分组，详情页分组显示、点开大图（双指缩放）；Drive 同步、PDF 导出、笔记本 PDF 都带全部图片。旧版单图读时兼容（文件名主体 = 题目 id）。
- 助手对话：题目详情「问助手」旁的「对话」从底部拉起，自动带上题目、图片（开了附图时）、错答和标准答案；先思路提示 → 分步 → 关键处停下提问 → 方法与错因；可无限追问，快捷芯片「举一反三」「换种讲法」「我懂了」；流式输出；对话存在题目里（Room `chat` 表，随题目同步）。
- 公式：答案、笔记、助手回复中的 LaTeX（`$…$`、`$$…$$`、`\(…\)`、`\[…\]`）和 Markdown 用本地 KaTeX + marked（`assets/rich`，WebView，不联网）渲染；纯文字仍用原生文字。
- 搜索与筛选：错题页顶部搜索图标展开搜索框；科目、标签、错因、日期、掌握状态在一个筛选 sheet 里。
- 已掌握：连续答对（良好/简单）达到阈值自动归档（「我的」里可改，默认 3 次，可关），也可手动；归档题默认不出现在列表和复习里，筛选里可看。
- 桌面小组件（Glance）：今天到期题数 + 最近一场考试倒计时，点一下进「复习」。
- 复习：FSRS-5 调度（重来/困难/良好/简单），每日提醒（WorkManager）。
- 统计：月历纸页 + 数字条；弱点分析（学科/错因/标签/知识点，按错误率、遗忘次数、FSRS 难度排序，可直接专项复习）。
- 考前模式：多场考试（名称、日期、科目），每场的目标 = 到期题 + 平分的考前未复习题（弱点优先），各场合并、越近的越先排；过期的考试自动收起。0.1.x 的单场考试自动迁移成一场。
- 导出：PDF（可选答案）、JSON 备份与导入。
- 存储：Google Drive appDataFolder 为准（网盘文件列表里看不到属于正常）；改动即同步，另有每小时一次的 PeriodicWork（需联网）；本地 Room 仅缓存（数据库 v3），缩略图 LRU 上限 50 MB。
- 笔记本：保存/修改的题按学科排队，每天（约 21:30 后、有网时，WorkManager）合并成**一份 PDF 来源**上传到「错题本 · 学科」笔记本（每题一页、含题图与文字，标题如「数学 错题 2026-12-17 (5题)」，修改过的题标「修订」）。笔记本来源上限约 300：一本到 280 个来源自动新建「错题本 · 数学 (2)」并改用最新的一本。「问助手」先复制提示词，立即把该学科排队的题（含当前题）传上去——学科还没有笔记本就先建——再用 Chrome Custom Tab 直接打开该笔记本页面；分享回来的文字挂到题目上。已在笔记本里、内容没改过的题再点「问助手」不会重复上传，直接打开笔记本；只有题目、答案、笔记、图片或科目真的改了才作为「修订」重新排队（标错因、复习、同步图片都不算），连点也只传一次。
- 自定义讲解：OpenAI 兼容接口（助手对话、自动归类科目、自动识别知识点），密钥存于 EncryptedSharedPreferences。

## Google Cloud 配置（已完成）

- GCP 项目：`cuotiben-518008`（项目号 `536250600386`），归属 422537976xingjunyue@gmail.com。应用默认把它作为 `x-goog-user-project` 请求头（「我的 → 笔记本」里可改）。
- Android OAuth 客户端：`536250600386-u684roq7c1ob57p38ec22n6l56so5u6d.apps.googleusercontent.com`
  - 包名：`app.cuotiben`
  - SHA-1：`3F:35:B0:E9:F6:45:16:78:BA:7E:E8:03:60:99:D3:59:7B:A2:AE:98`（仓库 `signing/debug.keystore`，所有 CI 包都用它签名）
  - 用的是 Identity `AuthorizationClient`，靠包名 + SHA-1 匹配客户端，代码里不需要写客户端 ID。
- 需启用 **Google Drive API**；如需笔记本，再启用 **Gemini Notebook API**（预览版，仅个人账号）。
- OAuth 同意屏幕：外部 / 测试模式，测试用户含 422537976xingjunyue@gmail.com（应用默认账号；要用其他账号也一并加入）；scope
  `https://www.googleapis.com/auth/drive.appdata` 与 `https://www.googleapis.com/auth/notebook`。
- 笔记本网页地址模板默认 `https://notebook.google.com/notebook/{id}`（`{id}` = API 名 `notebooks/` 后面的 UUID；notebooklm.google.com 已 301 到这里），设置里可改。

## 构建
CI（`.github/workflows/build.yml`）在 push 到 main 时跑单元测试、打包，并发布 `build-N` Release（附 APK）。

CI 里的 `LaunchSmokeTest`（Robolectric）会真实启动 `CuotiApp` + `MainActivity`，以全新安装、未登录、空数据和少量数据两种情况依次组合四个底栏页面；启动崩了 CI 就红、不发 Release。

## 崩溃安全网
未捕获异常会写到应用私有目录 `last_crash.txt`；下次启动先显示「上次崩溃了」页面（可「复制」出错信息），点「继续」照常进入。`Application.onCreate` 的每一步都各自兜底，任何一步失败都不会让应用起不来。
