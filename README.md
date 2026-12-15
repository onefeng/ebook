# 我的书房

局域网个人电子书服务。在网页上传 EPUB、TXT、PDF、MOBI、AZW3 或 DOCX，下载到 Android 后即可离线阅读，联网后自动同步进度。

## 文档导航

| 文档 | 内容 |
| --- | --- |
| [开发与测试](docs/development.md) | 连接模拟器或真机、构建 APK、运行测试 |
| [架构设计](docs/architecture.md) | 模块分工、存储、转换流程和进度同步 |
| [API 参考](docs/api.md) | 鉴权、图书下载、进度读写和管理接口 |
| [部署与恢复](docs/deployment.md) | Docker Compose、systemd、局域网 HTTPS、备份与恢复 |

## 快速上手

安装 Docker 和 Compose v2。在仓库根目录准备 [Compose 配置](.env.example)，将 `.env` 中四个空值分别填入不同的随机十六进制字符串（可用 `openssl rand -hex 32` 生成）。

```bash
cp -n .env.example .env
```

保存配置后启动服务。首次运行自动初始化空数据库，管理员只需创建一次。

```bash
docker compose build --builder default
docker compose up -d --wait
docker compose exec api ebook-admin create
```

默认仅本机可访问。局域网地址、端口和持久卷见 [Compose 部署](docs/deployment.md#docker-compose)。开发时也可[直接运行后端](docs/development.md#本地运行后端)。

## 开始阅读

1. 登录 [网页管理端](http://127.0.0.1:8000/admin/)，填写书名并上传图书。状态变为“可阅读”后即可下载。
2. [安装 Android 应用](docs/development.md)，在设置中填写服务根地址和 `EBOOK_READER_API_TOKEN` 的值。后端默认监听本机时，模拟器使用 `http://10.0.2.2:8000`。仅监听局域网 IP 时，模拟器和真机都使用该 IP。
3. 在书架选择图书，下载后打开。轻点屏幕中央显示目录和进度条，点两侧或左右滑动翻页。再次打开书架时，点“最近阅读”卡片即可续读。
4. 阅读流式图书时，点“排版”可调整字体、字号、行距和背景。PDF 保留原版式，支持缩放。
