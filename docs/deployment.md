# 部署与恢复

[返回首页](../README.md)

## Docker Compose

在仓库根目录操作。只需 Docker 和 Compose v2，worker 镜像内置 Calibre 和中文字体。首次配置见 [快速上手](../README.md#快速上手)。Compose 使用仓库根目录的 `.env`，本地开发使用 `backend/.env`。两份文件都不提交 Git。

| 服务 | 功能 |
| --- | --- |
| db | PostgreSQL 18，首次创建空卷时初始化数据库与应用账号，只在 Compose 网络中提供服务 |
| storage-init | 仅当书籍目录为空且归 root 所有时将其交给应用账号，不递归修改已有文件 |
| migrate | 等待数据库就绪后执行 Alembic 迁移，正常结束时状态为 Exited (0) |
| api | 提供管理页与阅读接口，就绪检查包含数据库连接和文件读写 |
| worker | 处理图书任务，健康检查读取数据库中的心跳时间 |

### 地址与密钥

默认地址为 `http://127.0.0.1:8000`。例如想让局域网设备通过 `http://192.168.1.122:8001` 访问，在根目录 `.env` 中设置以下变量并执行 `docker compose up -d --wait`。

```dotenv
EBOOK_BIND_IP=192.168.1.122
EBOOK_PORT=8001
EBOOK_ALLOWED_HOSTS=192.168.1.122,10.0.2.2
```

`POSTGRES_PASSWORD` 是数据库维护密码，`EBOOK_DB_PASSWORD` 是应用数据库密码。用十六进制字符串避免连接 URL 转义问题。初始化完成后修改环境变量不会自动修改已有数据库角色密码。网页管理员通过命令行单独创建，Android 使用 `EBOOK_READER_API_TOKEN`。使用 HTTPS 反代时将域名加入可信主机，并设置 `EBOOK_ENV=production`。

### 维护

```bash
docker compose ps -a
docker compose logs -f api worker
docker compose stop
docker compose up -d --wait
```

升级代码后先重新构建再启动。若 Linux 上构建容器无法解析域名而宿主机网络正常，可在本机 `.env` 中添加 `EBOOK_BUILD_NETWORK=host`。使用宿主机代理时可运行 `docker compose build --builder default --build-arg HTTP_PROXY --build-arg HTTPS_PROXY --build-arg http_proxy --build-arg https_proxy`。该设置只影响构建。

数据库保存在宿主机 `./data/postgres`，书籍和封面保存在 API 与 worker 共享的 `./data/ebook`。NAS 上请确认 UID 10001 对书籍目录有读写权限。不要删除数据目录来重试迁移。

若出现 `No 'script_location' key found`，检查镜像中的配置和迁移版本。修改 Dockerfile 后必须重新构建 API 镜像，迁移服务复用该镜像。

```bash
docker compose build api
docker compose run --rm --no-deps migrate alembic -c /app/alembic.ini heads
docker compose up -d
docker compose ps -a
```

`migrate` 和 `storage-init` 均应退出并显示 `Exited (0)`。若仍失败，运行 `docker compose logs --tail=80 migrate storage-init` 查看具体原因。

## systemd 与 HTTPS

服务模板启用了 `ProtectHome=true`，worker 无法使用个人主目录中的 Calibre。请将 Calibre 安装到系统路径。在 Debian 或 Ubuntu 上可用以下命令安装并以服务账号验证。先创建下文的 `ebook` 账号。

```bash
sudo apt install calibre
sudo -u ebook env PATH=/usr/local/bin:/usr/bin:/bin ebook-convert --version
sudo -u ebook env PATH=/usr/local/bin:/usr/bin:/bin ebook-meta --version
```

1. 将仓库放在 /opt/ebook，创建无特权的 ebook 系统账号及其可写目录 /var/lib/ebook。在 `/opt/ebook/backend` 运行 `uv sync --locked --no-dev`。Python 解释器及 Calibre 要位于服务账号可访问的系统路径。
2. 参考 [配置示例](../backend/.env.example) 创建 /etc/ebook.env，仅允许 root 和 ebook 服务账号读取。使用独立生产数据库、管理员密码及两个随机密钥。设 EBOOK_ENV=production、EBOOK_DATA_DIR=/var/lib/ebook/data、EBOOK_ALLOWED_HOSTS=books.home.arpa,127.0.0.1。API 和 worker 共享这个目录。默认监听 127.0.0.1。
3. 在 backend 下以服务账号加载生产环境变量，执行 .venv/bin/alembic upgrade head，首次运行再执行 .venv/bin/ebook-admin create。复制 [服务模板](../deploy/ebook@.service) 到 /etc/systemd/system/ 后执行以下命令。

```bash
systemctl daemon-reload
systemctl enable --now ebook@api.service ebook@worker.service
```

4. 按 [Caddy 示例](../deploy/Caddyfile) 设置局域网域名和反向代理。让内网 DNS 指向服务器，并确保客户端信任证书链。Android 正式版需系统信任的证书，或为该域名配置专用信任锚。检查 `/api/v1/health/ready` 和管理页面的 worker 心跳。

## systemd 配套备份和恢复

在维护窗口停止两个进程以冻结写入，使用同一批次目录保存数据库和文件。以下命令使用默认数据目录 `/var/lib/ebook/data`。PGDATABASE 为 PostgreSQL 工具使用的库名，连接参数由 PGHOST、PGPORT、PGUSER 和 .pgpass 提供。BACKUP 指向新建且权限受限的备份目录。

```bash
systemctl stop ebook@api ebook@worker
pg_dump -Fc -f "$BACKUP/ebook.dump" "$PGDATABASE"
tar -C /var/lib/ebook -cf "$BACKUP/data.tar" data
systemctl start ebook@worker ebook@api
```

恢复时先创建独立空库与空目录，以服务账号执行以下命令。使用同批次备份，保留原库和原目录以便回退。

```bash
pg_restore --exit-on-error -d "$NEW_DATABASE" "$BACKUP/ebook.dump"
tar -C "$RESTORE_ROOT" -xf "$BACKUP/data.tar"
```

切换两个进程的数据库连接和 EBOOK_DATA_DIR 到恢复库与恢复目录下的 data。保持目录在服务可写路径内。重新启动，核对心跳、图书数量、下载摘要与已保存的 Locator。单独保管生产环境配置和密钥。
