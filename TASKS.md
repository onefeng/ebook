# ebook 开发任务

需求依据为 [b.md](b.md)。每项括号内列出直接依赖，完成实现并通过该项验收后勾选。第一期可同时启动 P01、B01、A01。Android 可先用接口样例和本地 EPUB 开发，等到 R01 再连真实服务验收。

| 阶段 | 交付目标 | 验收入口 |
| --- | --- | --- |
| 一期 | 管理员上传 EPUB、TXT，Android 下载后可离线阅读并同步进度 | R01、R02 |
| 二期 | PDF 原样下载、缩放、翻页和续读 | F03 |
| 三期 | MOBI、AZW3、DOCX 经后端转换后复用 EPUB 阅读流程 | F06 |

首版只设一个管理员和一个逻辑阅读用户。API 与内置管理页共用 FastAPI 服务，独立 worker 轮询 PostgreSQL 任务表，二者共享本地数据目录。暂不建设用户管理、独立 Web 阅读端或 iOS 客户端。

## 一期 · 接口与工程基础

- [x] **P01 明确跨端接口约定**（无）按 `/api/v1` 整理阅读与管理接口的请求、响应和错误样例。统一 UUID、UTC ISO 8601、分页、阅读格式、鉴权、无封面和首次阅读的返回值。验收时用同一组样例展示书架、详情、进度及错误状态。
- [x] **B01 初始化后端**（无）按纲要建立 `backend/` 分层目录、Python 3.14+、uv 锁文件、FastAPI、Pydantic 2、测试及检查工具。提供 API 和 worker 入口。全新环境可执行 `uv sync` 并分别启动两个进程。
- [x] **B02 配置与请求日志**（B01）用 pydantic-settings 读取 `EBOOK_` 配置，提供脱敏示例并忽略本地密钥文件。生产默认密钥启动失败，可信 Host 生效，CORS 默认关闭。开发日志易读，生产 JSON 日志可按请求 ID 查看方法、路径、状态和耗时，不含凭据或文件内容。
- [x] **B03 建表与事务管理**（B02、P01）用 Alembic 建立 admins、books、reading_progress、conversion_jobs 及索引、外键和唯一约束。SQLAlchemy 2 + psycopg 3 异步访问，每个请求和任务独立 Session，关闭提交后过期，显式加载关联。真实 PostgreSQL 验证空库迁移、事务回滚、JSONB 往返和每书唯一进度。
- [x] **B04 统一错误与健康检查**（B03）透传或生成 `X-Request-ID`，错误返回 code、detail、request_id。验证 `GET /health/live` 仅检查进程，断库或数据目录不可写时 `GET /health/ready` 报告未就绪。下文接口路径均省略版本前缀。
- [ ] **B05 管理员与阅读鉴权**（B03）实现 `ebook-admin create`、Argon2id、登录退出、签名 HttpOnly 和 SameSite=Lax 会话、管理 JSON 鉴权及阅读 Bearer Token。验证不能创建第二个管理员，阅读令牌不能管理，缺少 CSRF 的写表单被拒，登录与上传限流、连续失败短暂锁定生效。

### P01 需要记录的边界决定

以下为建议，需在对应任务中用测试固定行为。

| 问题 | 建议处理 |
| --- | --- |
| 删除需先标记，纲要列出的图书状态没有删除态 | 增加可空的 deleted_at，标记后立即隐藏并禁止发布转换结果，清理完成再移除关联记录 |
| 上传时尚无最终阅读文件 | 最终 MIME、大小和校验和在处理期间允许为空，发布 ready 前校验齐全，下载校验使用最终文件摘要 |
| 服务端按最后写入生效，客户端还需比较更新时间 | PUT 成功后采用服务端 updated_at。离线时单独保存本地修改时间，重连先 GET，较新记录胜出，相同时间保留服务端版本。测试设备时钟偏差和重连期间并发写入的限制 |

## 一期 · 上传与转换

- [x] **B06 本地文件存储**（B02）流式写入 tmp，边写边计算 SHA-256 并限制大小，核对扩展名、MIME 和文件特征。同盘原子移动至 UUID 目录，固定文件名。验证超限、中断、伪造类型、路径穿越均不会留下可读文件。
- [x] **B07 上传入库**（B05、B06）实现 `POST /admin/books`，multipart 必填 title 和 book_file，选填 author 和 cover_file。管理员书名优先。验证空白书名被拒，成功后同时产生 pending 图书与 queued 任务，提交失败可清理残留，接口无需等待转换。
- [x] **B08 任务调度与恢复**（B03）实现独立串行 worker、异步轮询、`FOR UPDATE SKIP LOCKED` 领取、状态流转、心跳、递增退避和最多三次重试。验证两个领取者不重复执行，API 重启不丢任务，worker 中断后能回收超时任务，日志关联任务和书籍 ID。
- [x] **B09 EPUB 校验与发布**（B06、B08）校验归档结构、解压大小和条目路径，原样保留有效 EPUB。生成阅读文件元数据并发布 ready。验证原书与下载内容摘要一致，损坏文件、Zip Slip 和超限归档不会发布，最终失败原因可读。
- [x] **B10 TXT 转 EPUB**（B09）检测编码、统一为 UTF-8，转换后复用 EPUB 校验与发布。外部程序用参数列表、低权限用户、异步等待和超时限制。验证 UTF-8 与常见中文编码样本无乱码，超时可重试且无半成品发布。
- [x] **B11 封面处理**（B09）实现 extract_cover，优先使用上传图片，否则尝试提取内嵌封面，Pillow 输出受限尺寸的 WebP。验证上传覆盖内嵌封面、无封面仍可阅读、损坏图片有明确处理结果。
- [x] **B12 删除与清理**（B07、B08、B09）实现 `DELETE /admin/books/{book_id}`，同一事务标记删除并创建 cleanup 任务。验证转换中删除不会重新上架，文件删除失败可重试，重复清理安全，最终清除文件与关联进度。

## 一期 · API 与内置管理页

- [x] **B13 查询书架和详情**（B04、B05）实现 `GET /books` 和 `GET /books/{book_id}`。验证 limit、offset、query，仅暴露可读且未删除的书，详情中的格式、大小和资源链接与样例一致。
- [x] **B14 封面与下载**（B06、B13）实现 `GET /books/{book_id}/cover` 和 `GET /books/{book_id}/download`，按阅读格式流式返回正确 MIME。验证 ETag、Last-Modified、条件请求 304、Range 206、无效范围 416，分段拼接摘要与整本一致。
- [x] **B15 每书阅读进度**（B13）实现 `GET` 和 `PUT /books/{book_id}/progress`，完整保存 Locator JSONB 与 total_progression。验证 0 和 1 有效、越界被拒、未知 Locator 字段保留、重复写入更新时间且不同书互不覆盖。
- [x] **B16 管理查询与维护**（B07、B08）实现 `PATCH /admin/books/{book_id}`、`POST /admin/books/{book_id}/retry` 和 `GET /admin/jobs`。验证可改书名、作者和简介，失败可重试，重复点击不会创建多个活跃任务。
- [x] **W01 登录和管理列表**（B05、B16）用 Jinja2 实现登录退出、图书列表、状态筛选、失败原因、worker 最后心跳及待处理数量。验证退出后无法再访问受保护页面。
- [x] **W02 管理表单与状态刷新**（W01、B12）接入上传、选填封面、编辑、重试、删除确认，共用 Service。HTMX 局部刷新处理状态。关闭 HTMX 后所有核心表单仍能提交，缺失 CSRF 时数据不变。

## 一期 · Android

- [x] **A01 初始化单模块应用**（无）在 `android-app/` 配置 Kotlin DSL、Version Catalog、KSP、Hilt、Compose Material 3、单 Activity 导航和 Readium Kotlin 3.4+。按纲要核对 SDK 版本，在 API 24 上启动并切换书架、详情、阅读、设置四页。
- [ ] **A02 接入阅读 API**（A01、P01）用 Retrofit、OkHttp 和 kotlinx.serialization 实现六个阅读接口。设置页配置服务地址并保存到 DataStore，接入固定 Bearer Token。开发明文仅允许指定局域网地址。MockWebServer 验证地址切换、鉴权、超时及错误解析。
- [x] **A03 本地数据与离线状态**（A01、P01）用 Room 保存图书、下载状态、完整 Locator、修改时间和待同步标记，Repository 通过 Flow 提供状态。设备测试验证重启后缓存与未同步进度仍在。
- [x] **A04 书架和详情**（A02、A03）用 MVVM 和单向数据流展示 Coil 封面、书名、百分比、下载状态、文件信息及下载和继续阅读入口。验证首载、空列表、无封面、网络失败与断网读取缓存。
- [ ] **A05 下载与缓存清理**（A04）下载到应用私有目录，处理中断续传和远端文件变化，完成后再允许打开。验证残缺文件不会打开，断网可读已下载文件，设置页清缓存后下载状态重置且保留进度。
- [x] **A06 EPUB 阅读器**（A01、A03）用本地样本接入 Readium Navigator，支持翻页、目录、进度条跳转，位置变化先写 Room。验证两本书分别从各自 Locator 恢复，损坏文件有错误提示且可返回。
- [x] **A07 阅读偏好**（A06）实现字号调整、系统默认/衬线/无衬线字体和白色/护眼/夜间配色，使用纲要指定色值，打包自定义字体。设置页与阅读页共享 DataStore。验证重排后仍在原文附近，重启保留偏好。
- [x] **A08 进度同步**（A02、A06）防抖上传，离页或转后台立即尝试同步，断网交给 WorkManager 重试。验证重连按 P01 合并，旧请求完成不会清除新进度的待同步标记，书架百分比同步刷新。
- [x] **A09 串联下载与续读**（A05、A07、A08）从详情打开本地文件，首次阅读从开头开始，已有进度时恢复。验证下载完成、离线重启、切换图书和联网续读四条路径。

## 一期 · 联调与交付

- [x] **R01 端到端验收**（W02、B10、B11、B14、B15、A09）连接真实 PostgreSQL、API、worker 和 Android。分别上传带封面 EPUB 与无封面 TXT，确认就绪后可下载、离线换字体、退出续读、重连同步。另用损坏样本验证失败展示、重试和删除。核对 OpenAPI 与 P01 样例。
- [ ] **R02 部署与恢复演练**（R01）交付本地启动说明和一套 Compose 或 systemd 配置，包含迁移、创建管理员、共享卷、生产密钥替换及局域网 HTTPS 配置说明。验证重启后任务可继续，同一时间点恢复数据库和书籍目录后能下载并续读。

## 二期 · PDF

- [x] **F01 PDF 原样发布**（R02）扩展上传、校验、封面及下载流程。验证合法文件以 PDF MIME 返回且摘要不变，损坏文件无法上架。
- [x] **F02 PDF 阅读**（R02）按 format 路由到 Readium PDF，支持缩放、翻页、定位和进度恢复。验证固定版式下隐藏正文重排与字体控件。
- [x] **F03 PDF 联调**（F01、F02）上传多页 PDF，断点下载后离线翻页、重启续读、联网同步，回归 EPUB 和 TXT。

## 三期 · 更多输入格式

- [ ] **F04 MOBI 与 AZW3**（F03）增加格式识别并调用 Calibre ebook-convert。两种格式分别验证中文正文、目录、管理员指定书名及转换失败提示。
- [ ] **F05 DOCX**（F03）增加 DOCX 识别、归档安全校验及 Calibre 转换。验证含标题、图片和中文段落的样本，损坏文档可追踪失败原因。
- [x] **F06 全格式回归**（F04、F05）逐一验证六种格式从上传到续读的流程。除 PDF 外均走 EPUB 阅读器，确认失败文件不会出现在书架。

## 每项任务的测试与提交

- 后端随功能补 pytest、pytest-asyncio 和 HTTPX 测试。数据库并发与事务使用真实 PostgreSQL，worker 单测替换外部命令，联调使用实际转换工具。
- Android 随功能补 JUnit、协程测试、Turbine 和 MockWebServer 用例。Room 与 Compose 在设备或模拟器上验证。
- 按 [b.md](b.md) 的提交约定选择 feat、fix、docs、style、refactor、test 或 chore。后端工程建立后，每次提交前在 `backend/` 执行以下检查。

```bash
rtk uv run ruff format --check .
rtk uv run ruff check .
rtk uv run ty check
rtk uv run pytest
```
