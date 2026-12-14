# 开发与测试

[返回首页](../README.md)

## 本地配置

按 [快速上手](../README.md) 启动后端。完整变量见 [配置示例](../backend/.env.example)。修改配置后重启 API 和 worker。

| 场景 | 配置 |
| --- | --- |
| Android 模拟器 | 在 `EBOOK_ALLOWED_HOSTS` 中追加 `10.0.2.2`，应用填写 `http://10.0.2.2:8000` |
| 局域网真机 | 将 `EBOOK_HOST` 设为服务器局域网 IP，并将该 IP 加入 `EBOOK_ALLOWED_HOSTS`。应用填写服务器地址与端口 |
| 上传与转换 | `EBOOK_MAX_UPLOAD_MB` 默认 200，外部转换命令超时 `EBOOK_CONVERSION_TIMEOUT_SECONDS` 默认 300 秒 |
| 文件存储 | API 和 worker 的 `EBOOK_DATA_DIR` 必须指向同一目录。相对路径基于进程工作目录 |

调试版仅对 [白名单](../android-app/app/src/debug/res/xml/lan.xml) 内的地址允许明文 HTTP。更改白名单后重新构建。正式环境使用 [HTTPS](deployment.md)。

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
