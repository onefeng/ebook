# 我的书房

局域网个人电子书服务。FastAPI 提供管理页和 [阅读 API](API.md)，独立 worker 处理转换，Android 下载后可离线阅读。开发范围见 [TASKS.md](TASKS.md)。

## 本地启动

准备 Python 3.14、uv、PostgreSQL 和 Calibre。确保低权限运行账号能执行 `ebook-convert` 和 `ebook-meta`。测试环境使用 PostgreSQL 18 和 Calibre 9.20。创建专用空库并授权应用账号，进入 backend 目录。

```bash
rtk uv sync --locked
rtk cp -n .env.example .env
rtk uv run python -c "import secrets; print(secrets.token_hex(32), secrets.token_hex(32), sep='\\n')"
```

编辑 .env，填入实际的 EBOOK_DATABASE_URL，将两行随机值分别填入 EBOOK_SESSION_SECRET 与 EBOOK_READER_API_TOKEN。为模拟器访问，在 EBOOK_ALLOWED_HOSTS 中加入 10.0.2.2。真机访问时将 EBOOK_HOST 设为本机局域网 IP，可信主机列表加上该 IP。不要将密钥提交进仓库。

```bash
rtk uv run alembic upgrade head
rtk uv run ebook-admin create
rtk uv run ebook-api
```

另一个终端在同一目录运行 `rtk uv run ebook-worker`。打开 [管理页面](http://127.0.0.1:8000/admin/) 上传图书并等候处理完成。支持 EPUB、TXT（UTF-8 或 GB18030）、PDF、MOBI、AZW3、DOCX。上传时书名必填，封面可选，支持 JPEG、PNG 和 WebP。单进程限流按来源 IP 计数，登录每分钟 5 次、上传每分钟 20 次。转换失败最多自动重试三次。

## Android

安装 Android SDK 37、Build Tools 36.0.0 和 JDK，设置 ANDROID_HOME。验证环境使用 JDK 25。进入 android-app 目录。

```bash
rtk ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest
rtk ./gradlew :app:installDebug
```

设置页输入服务根地址与阅读令牌。模拟器可用 `http://10.0.2.2:8000`。Debug 明文地址白名单在 `app/src/debug/res/xml/lan.xml`，正式版用 HTTPS。选择图书下载，完成后打开。PDF 使用固定版式。缓存清理会移除所有下载文件并保留进度。

应用先保存 Locator 到 Room，防抖 4 秒后尝试同步，离开阅读页或转到后台时立即调度。失败由 WorkManager 重试。离线合并时本地时间较新才上传，同一时间保留服务器版本。设备时钟偏差会影响判断，GET 与 PUT 之间出现并发修改时以服务端最后成功写入为准。

## 测试

后端使用单独的、名称以 `_test` 结尾的临时数据库。测试会清空这个库中的应用表。使用专用测试配置设置 EBOOK_ENV=test、EBOOK_DATABASE_URL、两个密钥和 EBOOK_ALLOWED_HOSTS=localhost，先执行迁移。在 backend 中运行以下命令。

```bash
rtk uv run ruff format --check .
rtk uv run ruff check .
rtk uv run ty check
rtk uv run pytest
```

未提供测试库时会跳过数据库用例。缺少 Calibre 时跳过真实转换用例。Android 默认设备测试使用 `rtk ./gradlew :app:connectedDebugAndroidTest`。LiveTest 需要隔离的六本样书和测试设备，会清理应用缓存并写入测试进度。每种格式各一本，EPUB 书名以小写 epub 结尾。安装调试包和测试包后运行以下命令，测试地址和令牌由 shell 环境提供。

```bash
rtk adb shell am instrument -w -e class lan.ebook.LiveTest#allFormats -e address "$SERVER" -e token "$TEST_TOKEN" lan.ebook.test/androidx.test.runner.AndroidJUnitRunner
```

停止测试服务并保留应用数据，再运行离线续读测试。

```bash
rtk adb shell am instrument -w -e class lan.ebook.LiveTest#offline -e offline true lan.ebook.test/androidx.test.runner.AndroidJUnitRunner
```

恢复服务，重新打开应用，检查两本书的进度及服务端 PUT 日志。

## systemd 与 HTTPS

1. 将仓库放在 /opt/ebook，创建无特权的 ebook 系统账号及其可写目录 /var/lib/ebook。在 backend 运行 `rtk uv sync --locked --no-dev`。Python 解释器及 Calibre 要位于服务账号可访问的系统路径。
2. 参考 backend/.env.example 创建 /etc/ebook.env，仅允许 root 和 ebook 服务账号读取。使用独立生产数据库、管理员密码及两个随机密钥。设 EBOOK_ENV=production、EBOOK_DATA_DIR=/var/lib/ebook/data、EBOOK_ALLOWED_HOSTS=books.home.arpa,127.0.0.1。API 和 worker 共享这个目录。默认监听 127.0.0.1。
3. 在 backend 下以服务账号加载生产环境变量，执行 .venv/bin/alembic upgrade head，首次运行再执行 .venv/bin/ebook-admin create。复制 [服务模板](deploy/ebook@.service) 到 /etc/systemd/system/ 后执行以下命令。

```bash
rtk systemctl daemon-reload
rtk systemctl enable --now ebook@api.service ebook@worker.service
```

4. 按 [Caddy 示例](deploy/Caddyfile) 设置局域网域名和反向代理。让内网 DNS 指向服务器，并确保客户端信任证书链。Android 正式版需系统信任的证书，或为该域名配置专用信任锚。检查 `/api/v1/health/ready` 和管理页面的 worker 心跳。

## 配套备份和恢复

在维护窗口停止两个进程以冻结写入，使用同一批次目录保存数据库和文件。下方 PGDATABASE 为 PostgreSQL 工具使用的库名，连接参数由 PGHOST、PGPORT、PGUSER 和 .pgpass 提供。BACKUP 指向新建且权限受限的备份目录。

```bash
rtk systemctl stop ebook@api ebook@worker
rtk pg_dump -Fc -f "$BACKUP/ebook.dump" "$PGDATABASE"
rtk tar -C /var/lib/ebook -cf "$BACKUP/data.tar" data
rtk systemctl start ebook@worker ebook@api
```

恢复时先创建独立空库与空目录，以服务账号执行以下命令。使用同批次备份，保留原库和原目录以便回退。

```bash
rtk pg_restore --exit-on-error -d "$NEW_DATABASE" "$BACKUP/ebook.dump"
rtk tar -C "$RESTORE_ROOT" -xf "$BACKUP/data.tar"
```

切换两个进程的数据库连接和 EBOOK_DATA_DIR 到恢复库与恢复目录下的 data。保持目录在服务可写路径内。重新启动，核对心跳、图书数量、下载摘要与已保存的 Locator。单独保管生产环境配置和密钥。
