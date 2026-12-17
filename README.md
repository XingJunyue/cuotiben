# 错题本

个人错题本 Android 应用（Kotlin + Jetpack Compose，Butter Hatch 视觉风格，见 `DESIGN.md`）。

- 错题：拍照/相册/文字，学科、错解、正确答案、笔记、标签、知识点；每题一块 3:4 图版。
- 复习：FSRS-5 调度（重来/困难/良好/简单），每日提醒（WorkManager）。
- 统计：月历纸页 + 数字条；弱点分析（学科/标签/知识点，按错误率、遗忘次数、FSRS 难度排序，可直接专项复习）。
- 考前模式：设定考试日期与学科，每天的目标 = 到期题 + 平分的考前未复习题（弱点优先）。
- 导出：PDF（可选答案）、JSON 备份与导入。
- 存储：Google Drive appDataFolder 为准；本地 Room 仅缓存，缩略图 LRU 上限 50 MB。
- 笔记本：保存/修改的题按学科排队，每天（约 21:30 后、有网时，WorkManager）合并成**一份 PDF 来源**上传到「错题本 · 学科」笔记本（每题一页、含题图与文字，标题如「数学 错题 2026-12-17 (5题)」，修改过的题标「修订」）。笔记本来源上限约 300：一本到 280 个来源自动新建「错题本 · 数学 (2)」并改用最新的一本。「问助手」先复制提示词，立即把该学科排队的题（含当前题）传上去——学科还没有笔记本就先建——再用 Chrome Custom Tab 直接打开该笔记本页面；分享回来的文字挂到题目上。
- 自定义讲解：OpenAI 兼容接口（讲解、举一反三、自动识别知识点），密钥存于 EncryptedSharedPreferences。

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
