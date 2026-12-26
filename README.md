# 积读 Tsundoku

一个 **Mihon 风格** 的 Android 电子书阅读器。

书库首页以封面网格铺开，像 Mihon 的「书架」一样一眼看全；同时借鉴 [Readest](https://github.com/readest/readest) 的阅读体验，支持多来源聚合搜索与本地电子书导入。

> 名称「积读（つんどく）」取自日语「積読」——买书如山倒，读书如抽丝。

---

## 功能

### 书库（Mihon 式首页）
- 封面网格，自适应列数
- 阅读进度条 + 已读章节数
- 按书名 / 作者本地过滤
- 长按弹出操作菜单（详情 / 移除）

### 多来源
| 类型 | 说明 |
| --- | --- |
| 网页源 | 声明式 JSON 规则，用 CSS 选择器描述搜索、目录、正文，无需写代码 |
| OPDS | 标准书库目录协议，可下钻多级目录，书籍自动下载导入 |
| RSS / Atom | 订阅源当作一本连载书，每篇文章一章 |
| 本地文件 | EPUB / TXT / PDF |

添加来源时可直接选择 JSON 文件，不需要手动复制粘贴；支持 Tsundoku 网页源 / OPDS / RSS 配置，以及阅读（Legado）的 `bookSource` 单源或书源包。

### 全局搜索
- 在所有已启用来源中 **并发** 搜索
- 每个来源独立展示结果，带「已完成 x/y」进度与失败状态
- 「仅显示有结果」过滤
- 点击结果直接进入详情并加入书架

### 阅读
- TXT：自动识别 UTF-8 / GBK，按「第X章」「Chapter N」自动切分章节
- EPUB：整本解包到应用私有目录，章节以本地 XHTML 文件加载，图片 / CSS / 脚注保持完整
- PDF：基于系统 `PdfRenderer` 渲染，横向翻页
- 阅读主题：纸质 / 白纸 / 护眼 / 夜间
- 正文字号 13–34px 可调
- 默认按页左右翻页，可在阅读设置中切换为整章滚动；音量键在翻页模式下一页页翻，在滚动模式一屏屏滚动
- 长按选中文字后使用应用内批注工具条完成上色、笔记、复制或搜索，不再与系统选字工具条冲突
- 目录跳转、上一章 / 下一章、阅读进度自动保存

---

## 技术栈

- **Kotlin 2.0.21** + **Jetpack Compose**（Material 3）
- **Room** 持久化（书籍 / 章节 / 来源）
- **DataStore** 保存阅读设置
- **OkHttp** + **Jsoup** 抓取与解析
- **kotlinx.serialization** 描述来源规则
- 手写依赖容器 `AppContainer`，不依赖 Hilt / Koin，编译快、易读
- 无任何原生库 / NDK 依赖

```
app/src/main/java/app/tsundoku/reader/
├── data/
│   ├── import/      TXT / EPUB / PDF 导入器
│   ├── local/       Room 实体、DAO、数据库
│   ├── net/         HTTP 客户端（编码识别、下载）
│   ├── prefs/       阅读设置
│   ├── repo/        书库仓库
│   └── source/      来源引擎（web / opds / rss）
├── domain/model/    领域模型与来源规则定义
├── di/              AppContainer
└── ui/              Compose 页面（书架 / 发现 / 搜索 / 详情 / 阅读器 / 设置）
```

---

## 构建

环境要求：

- JDK 17+（推荐 21）
- Android SDK Platform 36、Build-Tools 36
- Gradle 由 wrapper 提供（8.14.3）

```bash
# Debug APK
./gradlew :app:assembleDebug

# 产物
app/build/outputs/apk/debug/app-debug.apk
```

也可以直接用 Android Studio 打开根目录同步构建。

### 发布签名

推送 `v*` 标签（例如 `v0.3.0`）会触发 Release 工作流：运行单测与 Lint、构建并验证签名 APK，然后发布到 GitHub Releases。标签版本必须与 `app/build.gradle.kts` 中的 `versionName` 一致；带 `-dev` / `-beta` 等后缀的标签会发布为 GitHub Pre-release。

仓库 Actions Secrets 需要配置：

- `RELEASE_KEYSTORE_BASE64`：发布 keystore 的 Base64 内容
- `RELEASE_STORE_PASSWORD`：keystore 密码
- `RELEASE_KEY_ALIAS`：签名密钥别名
- `RELEASE_KEY_PASSWORD`：签名密钥密码

本机构建使用同名的 `RELEASE_KEYSTORE_PATH`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD` 环境变量，或通过 `RELEASE_KEYSTORE_PROPERTIES` 指向仓库外的 `keystore.properties`。缺少签名配置时，Release 构建会明确失败，不会生成未签名安装包。

> 如果项目路径包含中文（例如 `D:\CRPEER\编程\Tsundoku`），`gradle.properties` 中已设置
> `android.overridePathCheck=true`，否则 AGP 会拒绝构建。

## 书籍存储

书籍按 Mihon 的“一本书 / 系列一个文件夹”方式组织。默认存放在应用私有目录，也可以在应用内 **更多 → 书籍存储位置** 通过系统文件夹选择器改为内部存储顶层的 `Tsundoku` 文件夹（不要选择受限制的系统 `Documents` / `Downloads`）。切换后已有本地书籍会复制迁移，旧位置文件暂时保留。

```
[存储位置]/
└── books/
    └── <书名>/
        ├── book.epub | book.txt | book.pdf   原始文件
        ├── cover.png                        封面
        ├── meta.json                        阅读进度、书签与批注
        └── pages/…                          EPUB 解包章节
```

元数据默认随书写入 `meta.json`，也可以在设置中改回应用私有目录。外部 SAF 存储模式下，EPUB 解包页作为应用私有阅读缓存保存，原始文件、封面和元数据仍位于用户选择的书籍文件夹中。

参考：[Mihon - Storage location](https://mihon.app/docs/faq/storage) · [Mihon - Local source](https://mihon.app/docs/guides/local-source/)

---

## 编写网页源

添加来源 → 选择「网页源」，粘贴 JSON：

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

- [ ] 书库分类 / 标签与排序
- [ ] 书籍详情页「换源」
- [ ] 章节批量下载与离线阅读
- [ ] 阅读器：翻页动画、行距 / 边距设置、TTS
- [ ] OPDS 搜索（OpenSearch）自动发现
- [x] 从文件管理器直接「用积读打开」（EPUB / TXT / PDF 自动导入并进入阅读器）
- [ ] 导入词库式 JS 源（类 Mihon 扩展，需沙箱）

---

## 免责声明

本项目不内置、不分发任何书籍内容。来源需由使用者自行添加，请确保你添加的来源与内容符合当地法律法规及站点服务条款。

---

## License

[MIT](LICENSE)
