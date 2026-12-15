# 架构设计

[返回首页](../README.md)

系统面向个人书房。一个管理员维护书库，所有阅读设备共享每本书的进度。管理端使用密码和签名会话，阅读端使用独立的 Bearer 令牌。具体请求见 [API 参考](api.md)。

## 组件与数据流

```text
浏览器 ──→ Jinja2 管理页 ──┐
                          ├─→ FastAPI 服务层 ──→ PostgreSQL
Android ─→ /api/v1 ───────┘         │                 ↑
                                   ↓                 │ 领取任务、更新状态
                               共享数据目录 ←── 独立 worker
                                                   └─→ Calibre
```

API 和 worker 运行在不同进程中，共用 [后端代码](../backend/src/ebook/)、数据库和数据目录。转换任务持久化到 PostgreSQL，API 重启不影响排队任务。

| 模块 | 职责 |
| --- | --- |
| [api](../backend/src/ebook/api/) 与 [admin](../backend/src/ebook/admin/) | 解析 HTTP 请求、鉴权，返回 JSON 或渲染管理页面 |
| [services](../backend/src/ebook/services/) 与 [repositories](../backend/src/ebook/repositories/) | 执行上传、编辑、删除和进度更新，管理事务与数据查询 |
| [storage](../backend/src/ebook/storage/) | 校验文件类型、限制大小、生成受控路径、写入和删除文件 |
| [worker](../backend/src/ebook/worker/) | 领取任务、转换文件、提取封面、清理文件并更新心跳 |

## 数据与文件

[SQLAlchemy 模型](../backend/src/ebook/models/) 定义表结构，[Alembic 迁移](../backend/migrations/versions/) 维护数据库版本。每个请求和 worker 事务独立使用异步 Session。

| 表 | 核心数据 |
| --- | --- |
| `admins` | 唯一管理员和 Argon2id 密码哈希 |
| `books` | 书名、作者、格式、状态、文件相对路径、阅读文件大小和 SHA-256 |
| `reading_progress` | 以图书 ID 为主键，保存完整 Locator JSONB、总进度和更新时间 |
| `conversion_jobs` | 任务类型、尝试次数、可执行时间、领取时间和失败原因 |
| `worker_heartbeat` | worker 最近一次心跳，供管理页显示 |

上传文件先写入 `EBOOK_DATA_DIR/tmp/`，再移动到 `books/{UUID}/original.{扩展名}`。转换产物为 `reading.epub`，封面为 `cover.webp`。原始文件名只用于展示。数据库和文件需按[同一时间点备份](deployment.md)。

## 从上传到上架

1. 管理员提供书名和原文件，可选上传 JPEG、PNG 或 WebP 封面。服务端校验文件，保存原件，在同一事务中创建图书和转换任务。
2. worker 用 `FOR UPDATE SKIP LOCKED` 领取任务，图书从 `pending` 进入 `processing`。领取超时的任务可重新领取。
3. worker 按下表处理原件，校验阅读文件并记录大小、MIME 和摘要。只有状态为 `ready` 且未标记删除的图书对阅读端可见。
4. 上传的封面优先使用。缺少封面时另排提取任务，提取失败不影响阅读。

| 上传格式 | 处理方式 | Android 阅读器 |
| --- | --- | --- |
| EPUB | 校验归档和阅读顺序，保留原件 | Readium EPUB |
| TXT | 按 UTF-8 或 GB18030 解码，直接生成带目录的 EPUB，跳过封面提取 | 小说分页器或 Readium EPUB |
| MOBI、AZW3、DOCX | Calibre 转为 EPUB，DOCX 先校验归档 | Readium EPUB |
| PDF | 校验后保留原件 | Readium PDF，支持缩放和翻页 |

转换失败后按 5、10、20 秒间隔重试。三次重试仍失败时，图书标记为 `failed`，管理员可查看原因并手动重试。删除时先写入 `deleted_at` 并创建清理任务，再由 worker 删除目录和关联记录。已删除图书不会因转换完成而重新上架。

## Android 离线阅读与同步

[Android 源码](../android-app/app/src/main/java/lan/ebook/) 使用 Compose 展示书架、详情和设置。DataStore 保存连接参数和阅读偏好，Room 保存书目、下载状态和进度。

阅读页会检查已下载的 EPUB。对于本项目生成的纯文本小说，[章节索引](../android-app/app/src/main/java/lan/ebook/Novel.kt) 从正文段落识别卷、章和序言，保留原始文件顺序和重复章号。[分页器](../android-app/app/src/main/java/lan/ebook/Pages.kt) 使用 Android StaticLayout 按屏幕尺寸、字体、字号和行距分页。已下载的书无需重新转换。含复杂版式的 EPUB、正文 HTML 超过 24 MiB 的文件及 PDF 使用 Readium Navigator。

- **下载**。Repository 将文件写入应用私有目录的临时文件，续传使用 Range 和 If-Range。大小和 SHA-256 都匹配后才标记为已下载。
- **定位**。小说按全书字符偏移计算进度，在 Locator 的 `locations.textOffset` 中保存页首位置，同时保留原资源路径和资源内进度。首次打开旧版记录时，按原资源内进度估算位置。普通 EPUB 和 PDF 使用 Readium Locator。
- **同步**。位置变化先写 Room，4 秒内没有新变化时由 WorkManager 尝试同步。离开阅读页或应用进入后台时立即调度，网络不可用时等待重试。
- **冲突**。客户端先读取服务端进度，仅在本地记录较新时上传，时间相同采用服务端版本。旧请求返回时不能清除新修改的待同步标记。设备时钟偏差会影响比较，读取和写入之间的并发更新仍以服务端最后成功写入为准。
