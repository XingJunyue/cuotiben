# 错题本

个人错题本 Android 应用（Kotlin + Jetpack Compose，Butter Hatch 视觉风格，见 `DESIGN.md`）。

- 错题：拍照/相册/文字，学科、错解、正确答案、笔记、标签、知识点；每题一块 3:4 图版。
- 复习：FSRS-5 调度（重来/困难/良好/简单），每日提醒（WorkManager）。
- 统计：月历纸页 + 数字条；弱点分析（学科/标签/知识点，按错误率、遗忘次数、FSRS 难度排序，可直接专项复习）。
- 考前模式：设定考试日期与学科，每天的目标 = 到期题 + 平分的考前未复习题（弱点优先）。
- 导出：PDF（可选答案）、JSON 备份与导入。
- 存储：Google Drive appDataFolder 为准；本地 Room 仅缓存，缩略图 LRU 上限 50 MB。
- 笔记本：保存时后台把题目作为来源上传到「错题本 · 学科」笔记本；「问助手」复制提示词并打开网页；分享回来的文字挂到题目上。
- 自定义讲解：OpenAI 兼容接口（讲解、举一反三、自动识别知识点），密钥存于 EncryptedSharedPreferences。

## 需要你在 Google Cloud 配置的东西

1. 新建（或选一个）GCP 项目，启用 **Google Drive API**；如需笔记本，再启用 **Gemini Notebook API**（预览版，仅个人账号）。
2. OAuth 同意屏幕：外部 / 测试模式，把 422537976xingjunyue@gmail.com（应用默认账号）加为测试用户；如要用其他账号，也一并加入；添加 scope
   `https://www.googleapis.com/auth/drive.appdata` 与 `https://www.googleapis.com/auth/notebook`。
3. 凭据 → 创建 OAuth 客户端 ID → **Android**：
   - 包名：`app.cuotiben`
   - SHA-1：`3F:35:B0:E9:F6:45:16:78:BA:7E:E8:03:60:99:D3:59:7B:A2:AE:98`（仓库 `signing/debug.keystore`，所有 CI 包都用它签名）
4. 应用内「我的 → 笔记本」可填 GCP 项目 ID（作为 `x-goog-user-project` 请求头）。笔记本网页地址模板默认
   `https://notebooklm.google.com/notebook/{id}`，如有变化可在设置里改。

## 构建
CI（`.github/workflows/build.yml`）在 push 到 main 时跑单元测试、打包，并发布 `build-N` Release（附 APK）。

CI 里的 `LaunchSmokeTest`（Robolectric）会真实启动 `CuotiApp` + `MainActivity`，以全新安装、未登录、空数据和少量数据两种情况依次组合四个底栏页面；启动崩了 CI 就红、不发 Release。

## 崩溃安全网
未捕获异常会写到应用私有目录 `last_crash.txt`；下次启动先显示「上次崩溃了」页面（可「复制」出错信息），点「继续」照常进入。`Application.onCreate` 的每一步都各自兜底，任何一步失败都不会让应用起不来。
