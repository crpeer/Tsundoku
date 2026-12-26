# Legado 书源接入与实测记录

> 数据来源：用户提供的 `Read最新2000+书源合集(3).json`（2640 个源，Legado / 「阅读 3.0」格式）。

## 支持范围（当前实现）

`data/source/legado/`

- `LegadoRule`：规则翻译
  - 选择器 `class.xxx` / `id.xxx` / `tag.xxx` / 多 class / 原生 CSS
  - 链式下钻 `class.list@tag.a@href`，索引 `tr.0`、`a.1`、`td.-1`
  - 列表与取值规则都支持 `||` 逐项回退；列表规则以 `-` 开头时倒序
  - 取值 `text` / `ownText` / `html` / `all` / `href` / `src` / 任意属性；兼容不带 `@` 的 `href`、`ownText` 写法
  - 全局后处理 `##正则`（删除匹配）与 `##正则##替换`
  - 占位符 `{{key}}` / `{{page}}` / `{{page-1}}` / `{{page+1}}` / `{{baseUrl}}`
  - `bookSourceUrl` 上的 `#标签` / `##标签` 会剥掉
  - 基础 JSONPath：`$.data.books[*]`、`$.name`、`{$.id}` 链接模板
- `LegadoJs`（Rhino 沙箱）：
  - 支持 `@js:` / `<js>` 规则、规则混合 JS 转换、JS 生成 `searchUrl` / `exploreUrl`、`{{表达式}}` 动态占位符
  - 支持 `@get:{变量}` 与 `java.put/get`；提供受限 `java.ajax`、`getCookie`、`base64Encode/Decode`、`md5Encode/md5Encode16`、`log/toast`
  - 禁止任意 Java 类/反射访问；单次脚本限制 3 秒，并统一在后台线程执行，避免阻塞界面
- `LegadoSource`：search / browse（自动加载 `exploreUrl` 分类）/ details（含 OpenGraph 回退）/ chapters（含 `tocUrl`）/ content
  - 默认带 `Referer`（站点根）与 `Accept-Language`，源自带 `header` 会覆盖
- `LegadoImporter`：导入 JSON（对象或数组），原样保存每个源的 JSON，便于后续扩展
- 发现页：有分类时自动加载第一个分类；没有分类但支持搜索时自动打开搜索框；请求 15 秒超时并可取消
- 失败提示：空响应、HTTP 403、浏览器验证、JavaScript / WebView 单页应用和规则不匹配会分别提示原因
- 登录：来源管理 / 发现页提供应用内 WebView 登录入口，用户在站点登录页填写账号密码，Cookie 自动同步到 OkHttp 并持久化到应用重启后

**不支持（会返回空/抛错并提示原因）**：`&&` 合并、`%%`、整页 WebView/JS 自动渲染抓取、浏览器验证绕过、交互式验证码自动识别。

## 实测（2026-12-26，模拟器 + 本机网络）

- 「轻之文库」发现页 JSON 榜单自动解析并显示 9 本书（含封面/作者）；搜索「龙族」返回 9 条结果；点开可加载 1618 章目录
- 「稻草书屋」的 `exploreUrl` 由 `@js:` 动态生成 12 个分类；自动加载首个分类并显示可点击书籍；全局搜索返回 18 条结果
- 全局搜索完成时，有结果的「轻之文库」「稻草书屋」自动置于顶部，其余无结果/失败来源排后
- 发现页与来源管理从站点加载 favicon / `bookSourceIcon`，加载失败时回退到名称首字
- 更新页扫描结果与时间写入持久化存储，强制退出并重启应用后仍保留
- 「换源」将书架中的《龙族》从「文本小说」切到「轻之文库」后，来源、封面、简介、6 章目录与阅读进度均正确更新
- 「换源小说」域名已跳转到广告页并返回 HTTP 204；界面明确提示“站点返回空内容”，不再误报规则不匹配
- 「轻小说机翻机器人」是纯 JS 单页应用；界面明确提示需要 WebView / JS，当前版本暂不支持
- 「稷下书院」「笔下文学」返回 HTTP 403，界面直接显示 HTTP 403 与 URL

## 早期巡检（2026-11-15，模拟器 + 本机网络）

用 `LegadoProbeTest` 巡检前 120 个「小说」源（关键词「龙族」，并发 10，单源 20s 超时）：

| 结果 | 数量 | 说明 |
| --- | --- | --- |
| 有结果 | **2** | 稻草书屋（18 条）、文本小说（100 条） |
| 失败 | 118 | 见下 |

失败原因分布：

- HTTP 403（站点 WAF 拦 UA/Referer）：樱下书院、笔下文学等
- 规则用了 JS / `@get:` / `<js>`：四库书屋、换源小说、阅读助手等
- 连接超时 / reset：轻之文库、机翻机器人等（网络抖动，重试可能成功）

> 结论：这批源偏「中文站 + 反爬 + JS 规则」，纯 HTML 兼容层只能覆盖一小部分。
> 想大幅提高命中率，下一步要么补 `@js:`（需要 JS 引擎），要么针对可用站点单独写 `WebSourceConfig`。

## 复现巡检

工程路径含中文会让 Gradle 单测 worker 报 `ClassNotFoundException`，所以先用联接（Junction）映射到 ASCII 路径：

```powershell
cmd /c mklink /J D:\tsundoku_build "D:\CRPEER\编程\Tsundoku"
$env:TSUNDOKU_SOURCES="E:\code\Android\tmp\sources.json"
$env:TSUNDOKU_KEYWORD="龙族"
$env:TSUNDOKU_LIMIT="120"
$env:TSUNDOKU_REPORT="E:\code\Android\tmp\probe-report.txt"
cd D:\tsundoku_build
.\gradlew.bat :app:testDebugUnitTest --tests "app.tsundoku.reader.LegadoProbeTest"
```

不设 `TSUNDOKU_SOURCES` 时只跑离线规则用例（`LegadoRule` 的四个断言），可以安全放进 CI。

## 调试入口

`adb shell am start -n app.tsundoku.reader/.MainActivity --es q 龙族`
直接打开全局搜索并自动搜索（模拟器命令行无法输入中文，用它来测）。
