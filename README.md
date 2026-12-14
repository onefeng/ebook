# 我的书房

局域网个人电子书服务。在网页上传 EPUB、TXT、PDF、MOBI、AZW3 或 DOCX，下载到 Android 后即可离线阅读，联网后自动同步进度。

## 文档导航

| 文档 | 内容 |
| --- | --- |
| [开发与测试](docs/development.md) | 连接模拟器或真机、构建 APK、运行测试 |
| [架构设计](docs/architecture.md) | 模块分工、存储、转换流程和进度同步 |
| [API 参考](docs/api.md) | 鉴权、图书下载、进度读写和管理接口 |
| [部署与恢复](docs/deployment.md) | systemd、局域网 HTTPS、备份与恢复 |

## 快速上手

准备 Python 3.14+、uv 和 PostgreSQL，创建空数据库并授予应用账号建表权限。

在运行 worker 的机器上[安装并验证 Calibre](docs/development.md#calibre)。它负责电子书格式转换和封面提取，`uv sync` 不会安装它。

### 1. 初始化后端

```bash
cd backend
uv sync --locked
cp -n .env.example .env
uv run python -c "import secrets; print(secrets.token_hex(32)); print(secrets.token_hex(32))"
```

编辑 `backend/.env`，填写数据库连接 `EBOOK_DATABASE_URL`，把生成的两行随机值分别填入 `EBOOK_SESSION_SECRET` 和 `EBOOK_READER_API_TOKEN`。使用模拟器时，在 `EBOOK_ALLOWED_HOSTS` 中追加 `,10.0.2.2`。

### 2. 启动服务

在当前终端执行迁移、首次创建管理员并启动 API。

```bash
uv run alembic upgrade head
uv run ebook-admin create
uv run ebook-api
```

另开终端，进入 `backend/`，运行 `uv run ebook-worker`。日常启动只需运行 API 和 worker。

### 3. 开始阅读

1. 登录 [网页管理端](http://127.0.0.1:8000/admin/)，填写书名并上传图书。状态变为“可阅读”后即可下载。
2. [安装 Android 应用](docs/development.md)，在设置中填写服务根地址和 `EBOOK_READER_API_TOKEN` 的值。后端默认监听本机时，模拟器使用 `http://10.0.2.2:8000`。仅监听局域网 IP 时，模拟器和真机都使用该 IP。
3. 在书架选择图书，下载后打开。轻点屏幕中央显示目录和进度条，点两侧或左右滑动翻页。再次打开书架时，点“最近阅读”卡片即可续读。
4. 阅读流式图书时，点“排版”可调整字体、字号、行距和背景。PDF 保留原版式，支持缩放。
