# 部署与恢复

[返回首页](../README.md)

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

## 配套备份和恢复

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
