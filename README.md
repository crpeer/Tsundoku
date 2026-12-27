# 积读 Tsundoku

[English](README.en.md) | 简体中文

一个以 **Mihon** 的书库与来源管理方式为灵感、同时借鉴 [Readest](https://github.com/readest/readest) 阅读体验的 Android 多来源电子书阅读器。

支持本地 EPUB / TXT / PDF，也能聚合网页源、OPDS、RSS / Atom 和阅读（Legado）书源；默认按电子书分页阅读，提供主题、排版、批注、书签、搜索与可迁移的 SAF 书籍目录。

> 名称「积读（つんどく）」取自日语「積読」——买书如山倒，读书如抽丝。

---

## 下载

- **稳定版**：[GitHub Releases](https://github.com/crpeer/Tsundoku/releases/latest)
- **开发预览**：[全部 Releases / Pre-release](https://github.com/crpeer/Tsundoku/releases)
- 系统要求：Android 8.0+（API 26+）
- 每个版本附带 APK 与 `.apk.sha256` 校验文件；开发预览使用与稳定版相同的发布签名，可覆盖升级，但功能仍可能继续调整

---

## 功能

### 书库

- Mihon 风格的封面网格书架，自适应列数
- 阅读进度条、已读章节与最近阅读排序
- 按书名 / 作者过滤书架
- 分类、标签、阅读状态，以及按最近阅读 / 书名 / 作者 / 进度排序与筛选
- 编辑书名、作者、简介、分类、标签和手动阅读状态
- 导入本地 EPUB / TXT / PDF，也支持从文件管理器直接「用积读打开」
- 从 HTTP(S) 文件直链下载并导入 EPUB / TXT / PDF（自动识别重定向、文件名与真实格式，拒绝普通网页）
- 在线章节批量离线缓存：支持进度、取消、失败继续重试与按书 / 全局清理
- 书籍详情、更换封面、移除书籍与保留 `meta.json`
- 书籍详情页「换源」：按书名搜索其他来源，保留阅读进度并尽量映射章节、批注和书签

### 多来源

| 类型 | 说明 |
| --- | --- |
| 网页源 | 声明式 JSON 规则，用 CSS 选择器描述搜索、目录与正文，无需写代码 |
| 阅读 / Legado | 支持 `bookSource` 单源与书源包，可直接从 JSON 文件导入并筛选；支持 CSS / XPath / 基础 JSONPath、Rhino 沙箱 JS 规则（`@js:` / `<js>` / 动态搜索地址与分类）、发现页分类、GET / POST、请求头、持久 Cookie、应用内 WebView 登录、分页目录与正文替换 |
| OPDS | 标准书库目录协议，可下钻目录并将书籍下载导入本地 |
| RSS / Atom | 将订阅源当作一本连载书，每篇文章作为一章 |
| 本地文件 | EPUB / TXT / PDF |

「添加来源」默认通过系统文件选择器直接读取 JSON 文件，不需要手动复制粘贴；手动填写 / 粘贴配置保留在高级选项中，示例模板仅作展示、不会预填输入框。发现页与来源管理优先显示站点图标。

### 搜索与更新

- 在所有已启用来源中并发搜索，按来源展示进度、结果与失败状态；有结果的来源自动置顶
- 支持「仅显示有结果」过滤，点击结果直接进入详情并加入书架
- 支持刷新来源目录与检查连载更新，最近一次更新记录与扫描时间在重启应用后保留
- 来源管理 / 发现页可打开应用内 WebView 登录页填写站点账号密码，登录 Cookie 会同步给网络层并持久保存
- 阅读器内置全书搜索，可定位到已缓存章节中的文字

### 阅读器

- **默认左右分页阅读**，可在阅读设置中切换为整章滚动
- 阅读设置可选择应用于“全局默认”或“仅本书”，每本书可独立覆盖并随时恢复跟随全局
- 点击区域（默认三栏、L 形、Kindle 式、边缘、左右两栏或禁用）与左右滑动翻页
- 音量键翻页：翻页模式一次一页，滚动模式一次一屏
- 翻页动画：无 / 滑动 / 覆盖 / 淡入
- 主题：跟随系统 / 纸质 / 白纸 / 护眼 / 夜间
- 排版：字号、行距、段距、首行缩进、页边距、字间距、词间距、两端对齐
- 字族：默认 / 宋体 / 黑体 / 楷体 / 等宽；支持字重与横排 / 竖排书写方向
- TXT：自动识别 UTF-8 / GBK，按「第X章」「Chapter N」等标题切分章节
- EPUB：加载原始 XHTML 与相对资源，保留图片、CSS 与脚注资源
- PDF：基于系统 `PdfRenderer` 逐页渲染与横向翻页
- 目录跳转、上一章 / 下一章、阅读进度自动保存
- 阅读时后台预取下一章并写入章节缓存
- **批注与书签**：长按选字后使用应用内工具条上色、写笔记、复制或在书中搜索；支持四种高亮颜色、笔记编辑、批注列表与书签
- 批注除 DOM 路径外还保存原文，作为排版或 DOM 变化后的回退定位依据

### 书籍存储

采用 Mihon 风格的「一本书一个文件夹」结构，便于随书备份和整体迁移：

```text
[存储位置]/
└── books/
    └── <书名>/
        ├── book.epub | book.txt | book.pdf   原始文件
        ├── cover.png                        封面
        ├── meta.json                        阅读进度、书签与批注
        └── pages/…                          EPUB 解包章节
```

- 默认存储在应用私有目录，可从 **更多 → 书籍存储位置** 通过 Android SAF 文件夹选择器改到内部存储顶层的 `Tsundoku` 文件夹
- 不要选择系统受限的 `Documents` / `Downloads` 目录
- 切换目录时会逐本复制迁移并显示进度，旧位置文件保留作为安全备份
- **存储健康检查**：只读扫描本地书籍文件、封面与孤儿目录，并检测外部 SAF 权限是否失效（不会自动删除文件）
- 元数据默认随书写入 `meta.json`，也可在设置中改回应用私有 `meta/` 目录
- 外部 SAF 模式下，原始文件、封面、元数据与迁移出的 EPUB 页面保存在用户选择的书籍文件夹中；之后新导入的外部 EPUB 以应用私有 `reader-cache` 作为解包阅读缓存

参考：[Mihon - Storage location](https://mihon.app/docs/faq/storage) · [Mihon - Local source](https://mihon.app/docs/guides/local-source/) · [Mihon - Reader settings](https://mihon.app/docs/guides/reader-settings)

### 备份与恢复

- 在 **更多 → 导出备份** 生成带版本与 SHA-256 校验的 ZIP，包含书库记录、章节缓存、来源、阅读进度、批注、书签和阅读设置
- **更多 → 从备份恢复** 会先显示确认提示；恢复时同名书籍的章节与批注由备份覆盖，备份之外的书籍保留
- v1 备份不包含本地原书文件（EPUB / TXT / PDF），书籍原文件仍位于存储位置，可随书籍目录一起备份

---

## 技术栈

- **Kotlin 2.0.21** + **Jetpack Compose / Material 3**
- **Room**：书籍、章节、来源、批注与书签持久化，带显式数据库迁移与升级前备份
- **DataStore**：阅读设置
- **OkHttp + Jsoup**：网络请求、HTML / EPUB / OPDS / RSS 解析
- **kotlinx.serialization**：来源规则、Legado 配置与 `meta.json`
- **Coil**：本地封面与网络封面加载
- **WebView + CSS 多栏分页**：正文排版、分页、选字批注与高亮
- **Android SAF（DocumentsContract）**：自定义存储目录与文件迁移
- 手写依赖容器 `AppContainer`，不依赖 Hilt / Koin
- 无自研原生代码，不使用 NDK
- 编译 / 目标 SDK 36，最低 Android 8.0（API 26）

```text
app/src/main/java/app/tsundoku/reader/
├── data/
│   ├── import/      TXT / EPUB / PDF 导入器
│   ├── local/       Room 实体、DAO、数据库迁移与备份
│   ├── net/         HTTP 客户端（编码识别、下载）
│   ├── prefs/       阅读设置
│   ├── repo/        书库、批注、更新仓库
│   ├── source/      来源引擎（web / legado / opds / rss）与 JSON 文件解析
│   └── storage/     书籍目录、SAF、metadata 与存储迁移
├── domain/model/    领域模型与来源规则定义
├── di/              AppContainer
└── ui/              Compose 页面（书架 / 更新 / 发现 / 搜索 / 详情 / 阅读器 / 更多）
```

---

## 构建与测试

环境要求：

- JDK 17+（推荐 21）
- Android SDK Platform 36、Build-Tools 36
- Gradle 由 wrapper 提供（8.14.3）

```bash
# 单元测试与 Lint
./gradlew :app:testDebugUnitTest :app:lintDebug

# Debug APK
./gradlew :app:assembleDebug

# 产物
app/build/outputs/apk/debug/app-debug.apk
```

也可以直接用 Android Studio 打开根目录同步构建。

> 如果项目路径包含中文（例如 `D:\CRPEER\编程\Tsundoku`），`gradle.properties` 中已设置
> `android.overridePathCheck=true`，否则 AGP 会拒绝构建。

### 发布与签名

推送 `v*` 标签会触发 Release 工作流：运行单测与 Lint、构建并验证签名 APK、生成 SHA-256 与 GitHub artifact attestation（构建来源认证），然后发布到 GitHub Releases。标签版本必须与 `app/build.gradle.kts` 中的 `versionName` 一致；带 `-dev` / `-beta` 等后缀的标签会自动发布为 GitHub Pre-release。

仓库 Actions Secrets 需要配置：

- `RELEASE_KEYSTORE_BASE64`：发布 keystore 的 Base64 内容
- `RELEASE_STORE_PASSWORD`：keystore 密码
- `RELEASE_KEY_ALIAS`：签名密钥别名
- `RELEASE_KEY_PASSWORD`：签名密钥密码

本机构建可使用 `RELEASE_KEYSTORE_PATH`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD` 环境变量，或通过 `RELEASE_KEYSTORE_PROPERTIES` 指向仓库外的 `keystore.properties`。缺少签名配置时，Release 构建会明确失败，不会生成未签名安装包。

---

## 编写网页源

将下面的配置保存为 `*.json` 文件，在 **添加来源 → 从 JSON 文件导入** 中选择；也可以在高级选项中手动粘贴。

```json
{
  "name": "示例站点",
  "base_url": "https://example.com",
  "lang": "zh",
  "search": {
    "url": "/search?q={{query}}&page={{page}}",
    "item": ".book-item",
    "title": "h3 a@text",
    "link": "h3 a@href",
    "cover": "img@src",
    "author": ".author@text"
  },
  "chapters": {
    "item": "#list dd a",
    "title": "@text",
    "link": "@href",
    "reverse": true
  },
  "content": {
    "selector": "#content",
    "remove": ["script", "style", ".ads"]
  }
}
```

规则语法 `css选择器@属性`：

| 写法 | 含义 |
| --- | --- |
| `h3 a@text` | 取文本 |
| `h3 a@href` | 取链接并补全为绝对地址 |
| `img@data-src` | 取任意属性 |
| `@text` | 元素自身文本 |
| `a@text\|\|.title@text` | 候选选择器，取第一个命中的 |

占位符：`{{query}}`（已 URL 编码）、`{{page}}`。

---

## 路线图

- [x] 从文件管理器直接「用积读打开」（EPUB / TXT / PDF 自动导入并进入阅读器）
- [x] 从 JSON 文件导入网页源 / OPDS / RSS / Legado 书源与书源包
- [x] 版本化完整备份 / 恢复（书库、来源、进度、批注、书签、阅读设置）
- [x] 网络层可取消、Cookie、同域限速与失败重试
- [x] 来源删除影响提示与只读存储健康检查
- [x] 默认分页阅读、滚动模式切换、点击 / 滑动 / 音量键翻页
- [x] 应用内选字批注、高亮、笔记、书签与逐页翻页动画
- [x] Mihon 风格一书一文件夹、SAF 自定义存储位置与书籍迁移
- [x] 书库分类、标签、阅读状态、排序筛选与书籍元数据编辑
- [x] 每本书独立覆盖阅读设置
- [x] 书籍详情页「换源」
- [x] 受限 Rhino JS 规则、应用内 WebView 登录与持久 Cookie
- [x] 章节批量下载与离线缓存管理（进度、取消、清理与单本 / 全局管理）
- [x] 通过网址直链下载并导入 EPUB / TXT / PDF
- [ ] 竖排多栏分页
- [ ] TTS 与自动朗读
- [ ] OPDS 搜索（OpenSearch）自动发现
- [ ] 导入词库式 JS 源（类 Mihon 扩展，需沙箱）

---

## 免责声明

本项目不内置、不分发任何书籍内容。来源需由使用者自行添加，请确保你添加的来源与内容符合当地法律法规及站点服务条款。

---

## License

[MIT](LICENSE)
