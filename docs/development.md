# 开发与测试

[返回首页](../README.md)

## Calibre

Calibre 是一套电子书管理工具。worker 调用 `ebook-convert` 将 TXT、MOBI、AZW3 和 DOCX 转成 EPUB，调用 `ebook-meta` 尝试提取封面。无需打开图形界面，Android 端也无需安装。

### 本地安装

以下命令使用 [Calibre 9.20.0 官方发布包](https://github.com/kovidgoyal/calibre/releases/tag/v9.20.0)，适用于 Linux x86_64。其他平台请从 [Calibre 下载页](https://calibre-ebook.com/download) 选择对应版本。若两个命令已可用，直接跳到验证步骤。

在运行 worker 的用户下执行。命令先校验下载包，再解压到用户目录并创建两个命令链接。若目标目录或链接已存在，先检查已有安装。

```bash
(
  set -eu
  archive=$(mktemp)
  trap 'rm -f "$archive"' EXIT
  curl -fL https://github.com/kovidgoyal/calibre/releases/download/v9.20.0/calibre-9.20.0-x86_64.txz -o "$archive"
  echo "7627722d7357a35fa5bf5524ea5f9ae2f11a08b46a9ec58d3120aa6412fa700e  $archive" | sha256sum -c -
  dest="$HOME/.local/opt/ebook-calibre-9.20.0"
  mkdir -p "$HOME/.local/opt" "$HOME/.local/bin"
  mkdir "$dest"
  tar -xJf "$archive" -C "$dest"
  ln -s "$dest/ebook-convert" "$HOME/.local/bin/ebook-convert"
  ln -s "$dest/ebook-meta" "$HOME/.local/bin/ebook-meta"
)
```

如果终端找不到上述命令，将下面这行加入 `~/.zshrc` 或 `~/.bashrc`，并在当前终端执行一次。

```bash
export PATH="$HOME/.local/bin:$PATH"
```

### 验证与排错

进入 `backend/`，在启动 worker 的同一终端检查两个命令。两条命令都应输出版本号。

```bash
uv run ebook-convert --version
uv run ebook-meta --version
```

如果导入 TXT 时提示找不到 `ebook-convert`，修正 PATH 后重启 `uv run ebook-worker`。已标记失败的图书可在管理页点击“重试”，无需重新上传。用 systemd 运行时请按[部署说明](deployment.md)检查服务账号的环境。

## 本地运行后端

准备 Python 3.14+、uv 和 PostgreSQL，创建空数据库并授予应用账号建表权限。

在运行 worker 的机器上[安装并验证 Calibre](#calibre)。它负责电子书格式转换和封面提取，`uv sync` 不会安装它。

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

### 网络与配置

完整变量见 [配置示例](../backend/.env.example)。修改配置后重启 API 和 worker。

| 场景 | 配置 |
| --- | --- |
| 后端监听 `127.0.0.1` | Android Studio 模拟器可通过 `http://10.0.2.2:8000` 访问开发机的回环地址。将 `10.0.2.2` 加入 `EBOOK_ALLOWED_HOSTS` |
| 后端监听 `192.168.1.122` | 将 `192.168.1.122` 加入 `EBOOK_ALLOWED_HOSTS`。模拟器和同一局域网的真机均填写 `http://192.168.1.122:8000` |
| 上传与转换 | `EBOOK_MAX_UPLOAD_MB` 默认 200，外部转换命令超时 `EBOOK_CONVERSION_TIMEOUT_SECONDS` 默认 300 秒 |
| 文件存储 | API 和 worker 的 `EBOOK_DATA_DIR` 必须指向同一目录。相对路径基于进程工作目录 |

调试版仅对 [白名单](../android-app/app/src/debug/res/xml/lan.xml) 内的地址允许明文 HTTP。更改白名单后重新构建。正式环境使用 [HTTPS](deployment.md)。

`EBOOK_HOST` 决定 API 监听哪个本机地址，`EBOOK_ALLOWED_HOSTS` 只校验请求的 Host。仅监听局域网地址时，模拟器请直接使用该地址。可先在设备浏览器打开 `http://192.168.1.122:8000/api/v1/health/ready`，确认返回 `{"ok":true}`。应用设置中只填服务根地址和阅读令牌。

## Android 构建

安装 Android SDK 37、Build Tools 36.0.0 和 JDK，设置 `ANDROID_HOME`。已验证 JDK 25，最低运行版本为 Android 7.0（API 24）。从仓库根目录执行以下命令，安装前连接设备或启动模拟器。

```bash
cd android-app
./gradlew :app:assembleDebug :app:installDebug
```

生成的安装包位于 `android-app/app/build/outputs/apk/debug/app-debug.apk`。

## 后端测试

**测试会清空应用表。** 仅使用名称以 `_test` 结尾的独立临时数据库。使用专用测试配置设置 EBOOK_ENV=test、EBOOK_DATABASE_URL、两个密钥和 EBOOK_ALLOWED_HOSTS=localhost，确认连接指向测试库后再迁移。在 backend 中运行以下命令。

```bash
uv run alembic upgrade head
uv run ruff format --check .
uv run ruff check .
uv run ty check
uv run pytest
```

未提供测试库时会跳过数据库用例。缺少 Calibre 时跳过真实转换用例。

## Android 测试

在 `android-app/` 运行 JVM 和设备测试。

```bash
./gradlew :app:testDebugUnitTest :app:connectedDebugAndroidTest
```

### 六种格式联调

LiveTest 需要隔离的六本样书和测试设备，会清理应用缓存并写入测试进度。每种格式各一本，EPUB 书名以小写 epub 结尾。在 shell 中设置测试服务根地址 `SERVER` 和阅读令牌 `TEST_TOKEN`。

```bash
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e class lan.ebook.LiveTest#allFormats -e address "$SERVER" -e token "$TEST_TOKEN" lan.ebook.test/androidx.test.runner.AndroidJUnitRunner
```

停止测试服务并保留应用数据，再运行离线续读测试。

```bash
adb shell am instrument -w -e class lan.ebook.LiveTest#offline -e offline true lan.ebook.test/androidx.test.runner.AndroidJUnitRunner
```

恢复服务，重新打开应用，检查两本书的进度及服务端 PUT 日志。
