# ebook项目开发纲要

开发个人在局域网内使用的看电子书的APP

## 技术栈

### 后端

#### 总体方案

后端采用模块化单体架构。API 服务、管理页面和格式转换 worker 共用一套业务代码，但作为独立进程运行：

```text
Android / 未来的 Web、iOS
              │
              ▼
       FastAPI JSON API
              │
       Service 业务层
        ├── PostgreSQL：元数据、进度、转换任务
        └── 本地文件系统：原书、标准化书籍、封面
              │
              ▼
      独立 Conversion Worker
        └── Calibre / EPUB 工具

浏览器 ──► FastAPI 内置管理页面（Jinja2 + HTMX）
```

第一版不采用微服务，不引入 Redis、消息队列和对象存储。耗时的格式转换通过 PostgreSQL 持久化任务表交给独立 worker，保证 API 进程重启后任务不会丢失。

#### 技术栈

- Python：3.14+
- Web 框架：FastAPI
- 数据校验：Pydantic 2 + pydantic-settings
- ORM：SQLAlchemy 2.x 异步模式
- PostgreSQL 驱动：psycopg 3 异步驱动
- 数据库迁移：Alembic
- 管理页面：Jinja2 + HTMX + 少量原生 CSS
- 密码哈希：Argon2id
- 图片处理：Pillow
- 书籍转换：Calibre `ebook-convert`
- 包和虚拟环境管理：uv
- 类型检查：ty
- 格式化和静态检查：ruff
- 单元及接口测试：pytest + pytest-asyncio + HTTPX
- 部署：Uvicorn；正式运行时由 systemd 或 Docker Compose 管理进程

数据库连接格式：

```text
postgresql+psycopg://gbrain:123456@127.0.0.1:5434/ebook
```

每个请求和每个 worker 任务独立创建一个 `AsyncSession`，禁止在并发任务之间共享 Session。Session 使用 `async_sessionmaker` 创建，并设置 `expire_on_commit=False`。

#### 工程结构

后端和安卓工程都放在当前仓库中：

```text
ebook/
├── backend/
│   ├── pyproject.toml
│   ├── uv.lock
│   ├── alembic.ini
│   ├── migrations/
│   ├── src/ebook/
│   │   ├── main.py
│   │   ├── api/
│   │   │   ├── dependencies.py
│   │   │   └── v1/
│   │   │       ├── books.py
│   │   │       ├── progress.py
│   │   │       └── admin.py
│   │   ├── admin/
│   │   │   ├── routes.py
│   │   │   ├── templates/
│   │   │   └── static/
│   │   ├── core/
│   │   │   ├── config.py
│   │   │   ├── security.py
│   │   │   ├── errors.py
│   │   │   └── logging.py
│   │   ├── db/
│   │   │   ├── base.py
│   │   │   └── session.py
│   │   ├── models/
│   │   ├── schemas/
│   │   ├── repositories/
│   │   ├── services/
│   │   ├── storage/
│   │   └── worker/
│   │       ├── main.py
│   │       ├── jobs.py
│   │       └── converters.py
│   └── tests/
│       ├── unit/
│       ├── integration/
│       └── api/
├── android-app/
└── b.md
```

各层职责：

| 层 | 职责 |
| --- | --- |
| API / Admin | HTTP 参数解析、鉴权、响应，不直接编写数据库业务逻辑 |
| Schema | API 请求和响应模型 |
| Service | 上传、转换、删除、进度保存等业务规则和事务边界 |
| Repository | SQLAlchemy 查询及持久化 |
| Storage | 文件路径、流式写入、原子移动、删除和校验 |
| Worker | 领取持久化任务并调用外部转换程序 |

#### 数据模型

##### `admins`

只保留一个管理员账号，不实现用户管理功能。

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | UUID | 主键 |
| `username` | varchar | 唯一用户名 |
| `password_hash` | varchar | Argon2id 哈希，禁止保存明文 |
| `created_at` | timestamptz | 创建时间 |
| `updated_at` | timestamptz | 更新时间 |
| `last_login_at` | timestamptz nullable | 最后登录时间 |

管理员通过命令行初始化，例如 `uv run ebook-admin create`，不在代码中内置默认密码。

##### `books`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | UUID | 主键，同时作为文件目录名 |
| `title` | varchar | 必填书名 |
| `author` | varchar nullable | 作者 |
| `description` | text nullable | 简介 |
| `status` | varchar | `pending`、`processing`、`ready`、`failed` |
| `source_format` | varchar | 原文件格式 |
| `reading_format` | varchar nullable | 最终阅读格式，通常为 `epub` 或 `pdf` |
| `original_filename` | varchar | 仅用于展示，不直接作为磁盘路径 |
| `original_path` | varchar | 原文件相对路径 |
| `reading_path` | varchar nullable | 转换后文件相对路径 |
| `cover_path` | varchar nullable | 封面相对路径 |
| `mime_type` | varchar | 最终阅读文件 MIME 类型 |
| `file_size` | bigint | 最终文件大小 |
| `sha256` | char(64) | 文件完整性校验和 |
| `error_message` | text nullable | 转换失败原因 |
| `created_at` | timestamptz | 创建时间 |
| `updated_at` | timestamptz | 更新时间 |

为 `status`、`created_at`、`title` 建索引。文件路径只能保存相对于数据目录的受控路径，禁止接受客户端提交的服务器文件路径。

##### `reading_progress`

当前只有一个逻辑阅读用户，因此每本书只有一条进度记录。

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `book_id` | UUID | 主键并外键关联 `books.id` |
| `locator` | JSONB | Readium Locator 完整数据 |
| `total_progression` | double precision | `0.0` 到 `1.0` |
| `updated_at` | timestamptz | 服务端最后写入时间 |

后续如果增加多用户，只需将主键调整为 `(user_id, book_id)`，API 的 Locator 结构不需要变化。

##### `conversion_jobs`

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | UUID | 主键 |
| `book_id` | UUID | 关联图书 |
| `job_type` | varchar | `convert`、`extract_cover`、`cleanup` |
| `status` | varchar | `queued`、`running`、`succeeded`、`failed` |
| `attempts` | integer | 已执行次数 |
| `available_at` | timestamptz | 下次可执行时间 |
| `locked_at` | timestamptz nullable | worker 领取时间 |
| `last_error` | text nullable | 最后一次错误 |
| `created_at` | timestamptz | 创建时间 |
| `finished_at` | timestamptz nullable | 完成时间 |

worker 使用 `SELECT ... FOR UPDATE SKIP LOCKED` 原子领取任务。第一版单 worker 串行转换即可，失败最多重试三次并使用递增退避时间。

#### 文件存储

PostgreSQL 只保存元数据，不保存 EPUB、PDF 和封面二进制内容。默认数据目录通过 `EBOOK_DATA_DIR` 配置：

```text
data/
├── books/
│   └── {book_uuid}/
│       ├── original.{ext}
│       ├── reading.epub
│       └── cover.webp
└── tmp/
```

文件处理规则：

1. 上传时以流式方式写入 `tmp`，不能一次性把整本书读入内存。
2. 写入过程中计算 SHA-256，并检查上传大小上限。
3. 校验扩展名、MIME 类型和实际文件特征，不能只信任客户端文件名。
4. 写入成功后使用同一文件系统内的原子重命名移动到图书目录。
5. 磁盘文件名由服务端固定生成，原始文件名只保存到数据库用于展示。
6. 删除图书时先标记并创建清理任务，再清除文件，避免数据库事务与文件操作不一致。
7. 下载接口支持 `ETag`、`Last-Modified` 和 HTTP Range，便于断点下载和缓存。

第一版使用本地磁盘即可。未来如果改用 MinIO/S3，只替换 `Storage` 接口实现，业务层和 API 不变。

#### 上传与格式转换流程

```text
管理员提交书名、原文件、可选封面
              │
              ▼
校验表单和文件 → 流式保存原文件 → 创建 books 记录
              │
              ▼
      创建 conversion_jobs 任务
              │
              ▼
worker 领取任务并进行转换/校验/封面提取
              │
       ┌──────┴──────┐
       ▼             ▼
     ready          failed
  可供客户端下载   保存可读错误信息
```

格式处理规则：

- EPUB：校验基本结构后直接作为阅读文件，不重复有损转换。
- TXT：检测编码后转换为 EPUB，统一使用 UTF-8。
- MOBI、AZW3、DOCX：通过 Calibre `ebook-convert` 转换为 EPUB。
- PDF：不转换，直接作为固定版式阅读文件。
- 封面：优先使用管理员上传的封面；未上传时尝试从书籍中提取；最终统一生成尺寸受控的 WebP 文件。
- 管理员输入的书名优先级高于文件内嵌元数据，书名始终必填。

转换必须在独立 worker 中执行，不使用 FastAPI `BackgroundTasks` 承担长时间任务。调用外部程序时使用参数列表并禁止 `shell=True`，同时配置超时、文件大小限制、解压后大小限制和低权限运行用户，防止恶意压缩包、路径穿越和命令注入。

#### JSON API

API 统一使用 `/api/v1` 前缀，响应时间使用 UTC ISO 8601，ID 使用 UUID。FastAPI 自动生成 OpenAPI 文档，供 Android、未来的 Web 和 iOS 共用。

##### 阅读端接口

```http
GET  /api/v1/health/live
GET  /api/v1/health/ready

GET  /api/v1/books?limit=20&offset=0&query=
GET  /api/v1/books/{book_id}
GET  /api/v1/books/{book_id}/cover
GET  /api/v1/books/{book_id}/download

GET  /api/v1/books/{book_id}/progress
PUT  /api/v1/books/{book_id}/progress
```

列表接口只返回 `status=ready` 的图书。下载接口根据 `reading_format` 返回 EPUB 或 PDF，并支持条件请求和断点下载。

进度更新请求：

```json
{
  "locator": {
    "href": "chapter/03.xhtml",
    "type": "application/xhtml+xml",
    "locations": {
      "progression": 0.42,
      "totalProgression": 0.268
    }
  },
  "total_progression": 0.268
}
```

服务端校验 `total_progression` 范围并以服务端时间更新 `updated_at`。当前采用“最后一次成功写入优先”的冲突策略。

##### 管理接口

管理页面内部调用同一套 Service，不复制业务逻辑。需要保留 JSON 管理接口，便于未来独立管理前端：

```http
POST   /api/v1/admin/books
PATCH  /api/v1/admin/books/{book_id}
DELETE /api/v1/admin/books/{book_id}
POST   /api/v1/admin/books/{book_id}/retry
GET    /api/v1/admin/jobs
```

上传接口使用 `multipart/form-data`，字段至少包括：

- `title`：必填。
- `author`：选填。
- `book_file`：必填。
- `cover_file`：选填。

错误响应统一包含稳定错误码、可读说明和请求 ID：

```json
{
  "code": "BOOK_CONVERSION_FAILED",
  "detail": "书籍转换失败",
  "request_id": "uuid"
}
```

#### 内置管理页面

管理页面由 FastAPI 直接提供，不单独建设前端工程，避免引入 Node.js 构建链。第一版包含：

1. 管理员登录、退出。
2. 图书列表和状态筛选。
3. 上传图书及可选封面。
4. 编辑书名、作者和简介。
5. 查看转换失败原因并重试。
6. 删除图书。

页面使用 Jinja2 服务端渲染；HTMX 只用于上传状态刷新、删除确认等局部交互。即使 HTMX 加载失败，核心表单也应能够正常提交。

#### 鉴权与安全

系统不实现注册、用户列表、角色和权限管理，只区分管理员操作与阅读端访问：

- 管理页面：用户名密码登录，成功后使用签名的 `HttpOnly`、`SameSite=Lax` Cookie。
- 管理 JSON API：使用管理员会话或独立管理 Token。
- Android 阅读 API：使用配置在环境变量中的固定 Bearer Token。
- 密码：使用 Argon2id 哈希，禁止明文和可逆加密。
- 表单：所有有副作用的管理表单必须校验 CSRF Token。
- CORS：默认关闭；原生 Android 不需要 CORS。未来增加独立 Web 前端时只放行明确来源。
- Host：配置可信 Host，正式环境不接受任意 `Host` 请求头。
- 日志：禁止记录密码、Token、Cookie 和上传文件内容。
- 密钥：全部通过环境变量或独立 `.env` 注入，`.env` 不提交 Git。
- 限流：登录接口和上传接口增加简单限流，连续登录失败后短暂锁定。

开发环境数据库密码仅用于本机。正式部署必须修改数据库密码、管理员密码、Session Secret 和 API Token。

#### 配置项

配置统一由 `pydantic-settings` 读取，环境变量使用 `EBOOK_` 前缀：

```text
EBOOK_ENV=development
EBOOK_DATABASE_URL=postgresql+psycopg://gbrain:123456@127.0.0.1:5434/ebook
EBOOK_DATA_DIR=./data
EBOOK_SESSION_SECRET=change-me
EBOOK_READER_API_TOKEN=change-me
EBOOK_MAX_UPLOAD_MB=200
EBOOK_CONVERSION_TIMEOUT_SECONDS=300
EBOOK_ALLOWED_HOSTS=127.0.0.1,localhost
EBOOK_LOG_LEVEL=INFO
```

启动时校验关键配置。生产环境发现默认 Secret 或 Token 时直接拒绝启动。

#### 异步与事务原则

1. HTTP、数据库访问和 subprocess 等待使用异步 API。
2. 每个请求使用独立 AsyncSession，Service 明确事务边界。
3. 禁止隐式 ORM 懒加载；查询时显式加载响应所需数据。
4. CPU 密集型和长时间文件转换全部放到 worker，不阻塞 API 事件循环。
5. 小型磁盘操作使用线程池封装；大文件上传和下载使用流式处理。
6. 数据库提交成功但文件操作失败时，记录可重试清理任务，不静默忽略不一致状态。

#### 日志与健康检查

- 每个 HTTP 请求生成或透传 `X-Request-ID`。
- 开发环境输出易读日志，正式环境输出 JSON 结构化日志。
- 记录请求方法、路径、状态码、耗时、任务 ID 和图书 ID。
- `/health/live` 只检查进程存活。
- `/health/ready` 检查数据库连接和数据目录读写状态。
- worker 定期更新心跳；管理页面显示最后心跳和待处理任务数量。

#### 测试方案

- 单元测试：Service、格式判断、进度校验、路径安全和鉴权逻辑。
- Repository 测试：使用真实 PostgreSQL，验证 JSONB、事务和任务并发领取。
- API 测试：HTTPX 调用 ASGI 应用，覆盖成功、鉴权失败、参数错误和文件下载。
- 管理页面测试：登录、CSRF、上传、编辑、删除和重试。
- Worker 测试：使用小型 EPUB/TXT/PDF 样本，外部转换命令通过测试替身隔离。
- 安全测试：超大文件、伪造扩展名、损坏 EPUB、Zip Slip 和路径穿越。

每次提交至少执行：

```bash
uv run ruff format --check .
uv run ruff check .
uv run ty check
uv run pytest
```

#### 开发与部署

本地开发至少运行三个进程：

```text
PostgreSQL
FastAPI API/Admin
Conversion Worker
```

推荐启动顺序：

```bash
uv sync
uv run alembic upgrade head
uv run ebook-api
uv run ebook-worker
```

正式部署推荐使用 Docker Compose 或 systemd 管理：

```text
Caddy/Nginx
    └── FastAPI API/Admin
PostgreSQL
Conversion Worker
共享书籍数据卷
```

API 和 worker 必须挂载同一个书籍数据目录。数据库和书籍目录都需要定期备份；恢复时二者应使用同一备份时间点，避免数据库记录与磁盘文件不一致。

### 前端（安卓）

#### 总体方案

采用原生 Android 技术栈：

- 开发语言：Kotlin
- UI：Jetpack Compose + Material 3
- 页面导航：单 Activity + Navigation Compose
- 架构：MVVM + Repository + 单向数据流（UDF）
- 阅读引擎：Readium Kotlin Toolkit 3.4+
- 网络：Retrofit + OkHttp + kotlinx.serialization
- 本地数据库：Room
- 偏好设置：DataStore
- 图片加载：Coil
- 依赖注入：Hilt
- 异步编程：Kotlin Coroutines + Flow
- 后台任务：WorkManager
- 构建：Gradle Kotlin DSL + Version Catalog + KSP

最低支持 Android 7.0（API 24）。`compileSdk` 使用 Readium 当前稳定版要求的版本，`targetSdk` 使用项目开发时的最新稳定版本。

#### 选型说明

1. 项目当前只需要安卓端，采用 Kotlin 原生开发，不引入 Flutter 或 React Native。
2. 普通业务页面使用 Jetpack Compose，阅读页面使用 Readium 提供的 Navigator。
3. 不自行使用 WebView 从零开发 EPUB 阅读器，避免重复处理 EPUB 解析、分页、目录、字体、主题和阅读位置定位。
4. 初期采用单 Gradle 模块，通过包结构划分功能；功能扩大后再拆分 `core-network`、`core-database`、`feature-reader` 等模块。

建议目录结构：

```text
android-app/
├── app/
│   └── src/main/java/.../
│       ├── data/
│       │   ├── local/
│       │   ├── remote/
│       │   ├── model/
│       │   └── repository/
│       ├── reader/
│       ├── ui/
│       │   ├── bookshelf/
│       │   ├── bookdetail/
│       │   ├── reader/
│       │   └── settings/
│       └── di/
├── gradle/libs.versions.toml
└── build.gradle.kts
```

#### 书籍格式处理

安卓端不分别实现不同格式的解析器。后端负责将适合流式阅读的格式统一转换为 EPUB，安卓端主要负责 EPUB 和 PDF 的展示。

| 上传格式 | 后端处理 | 安卓端阅读方式 |
| --- | --- | --- |
| EPUB | 保留原文件 | Readium EPUB |
| TXT | 转换为 EPUB | Readium EPUB |
| MOBI/AZW3 | 使用 Calibre 等工具转换为 EPUB | Readium EPUB |
| DOCX | 转换为 EPUB | Readium EPUB |
| PDF | 保留原文件 | Readium PDF |

EPUB 等流式格式支持字号、字体、背景色和重新排版。PDF 是固定版式，只提供缩放、翻页等能力，不保证更换正文字体和字号。

实施优先级：

1. 第一期：EPUB、TXT（TXT 由后端转换为 EPUB）。
2. 第二期：PDF。
3. 第三期：MOBI、AZW3、DOCX，由后端转换为 EPUB。

#### 安卓端数据流

```text
FastAPI
  ├── 图书列表和详情
  ├── 封面
  ├── 图书文件
  └── 阅读进度
          │
          ▼
Retrofit / OkHttp
          │
      Repository
       ├── Room：图书缓存、下载状态、阅读进度
       ├── DataStore：服务地址、字体、字号、背景设置
       └── 应用私有目录：EPUB、PDF 文件
          │
          ▼
Compose UI + Readium Navigator
```

书籍下载到应用私有目录后再交给 Readium 打开。这样局域网暂时断开时，已经下载的书仍然可以继续阅读。

#### 阅读进度

阅读进度不能只保存页码，因为修改字体和字号后页码会发生变化。使用 Readium Locator JSON 表示准确阅读位置，同时冗余保存总进度，便于在书架显示百分比。

示例：

```json
{
  "book_id": "uuid",
  "locator": {
    "href": "chapter/03.xhtml",
    "type": "application/xhtml+xml",
    "locations": {
      "progression": 0.42,
      "totalProgression": 0.268
    }
  },
  "total_progression": 0.268,
  "updated_at": "2026-12-03T10:20:30Z"
}
```

后端 PostgreSQL 使用 `jsonb` 保存 `locator`。同步策略如下：

1. 阅读过程中先将进度写入 Room。
2. 进度变化经过数秒防抖后同步到后端。
3. 离开阅读页或应用进入后台时立即同步。
4. 网络不可用时标记为待同步，由 WorkManager 恢复网络后重试。
5. 多端进度冲突时，以 `updated_at` 较新的记录为准。

#### 安卓端所需接口

```http
GET /api/v1/books
GET /api/v1/books/{book_id}
GET /api/v1/books/{book_id}/cover
GET /api/v1/books/{book_id}/download

GET /api/v1/books/{book_id}/progress
PUT /api/v1/books/{book_id}/progress
```

图书详情返回示例：

```json
{
  "id": "uuid",
  "title": "书名",
  "author": "作者",
  "format": "epub",
  "cover_url": "/api/v1/books/{book_id}/cover",
  "download_url": "/api/v1/books/{book_id}/download",
  "file_size": 1024000,
  "updated_at": "2026-12-03T10:20:30Z"
}
```

#### APP页面

第一版包含以下页面：

1. 书架：显示封面、书名、下载状态和阅读百分比。
2. 图书详情：下载、继续阅读和文件信息。
3. 阅读页：正文、目录、进度条、字体、字号和背景设置。
4. 设置页：后端地址、默认阅读偏好和缓存清理。

阅读背景提供三种预设：

| 模式 | 背景色 | 文字色 |
| --- | --- | --- |
| 白色 | `#FFFFFF` | `#202124` |
| 护眼 | `#F3EED9` | `#3D392E` |
| 夜间 | `#121212` | `#D8D8D8` |

字体提供系统默认、衬线、无衬线三种选择。自定义字体随 APP 打包，保证不同设备显示效果一致。

#### 局域网与安全

1. 后端地址不写死，通过设置页配置并保存到 DataStore，例如 `http://192.168.1.10:8000`。
2. 开发阶段可以通过 Android Network Security Config 仅对指定局域网地址开放 HTTP 明文访问。
3. 正式使用时建议在 FastAPI 前配置 Caddy 或 Nginx，提供局域网 HTTPS。
4. Web 管理端的上传、删除等管理接口必须鉴权。
5. 安卓端不实现用户系统，可以使用一个固定 API Token 访问阅读接口。

#### 测试方案

- ViewModel、Repository：JUnit + kotlinx-coroutines-test
- 接口层：MockWebServer
- Flow 状态：Turbine
- Room：Android Instrumentation Test
- Compose 页面：Compose UI Test
- 阅读器重点测试：不同 EPUB、异常文件、字体切换、进度恢复和离线阅读

## 开发环境
数据库：postgres
host:127.0.0.1,port:5434,user:gbrain, password:123456,database:ebook


## 产品需求
1. 后端接口清晰通用，可为不同端提供一套接口（web,安卓，ios）
2. APP界面简单清晰：满足电子书的一些基本，调字体大小，不同背景（3种），字体格式（3种）
3. 只需要有个admin管理员即可，不用“用户管理”
4. 可以在web管理页面上传不同格式的书籍，书名必填，封面选填（web管理页面简单内置到后端即可）
5. 需要保存每本书的阅读进度



## git提交说明

feat：新功能（feature）
fix：修补bugfix：修补bug
docs：文档（documentation）
style： 格式（不影响代码运行的变动）
refactor：重构（即不是新增功能，也不是修改bug的代码变动）
test：增加测试
chore：构建过程或辅助工具的变动
