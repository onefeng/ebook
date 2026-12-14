# 阅读与管理接口

服务运行后访问 `/docs` 或 `/openapi.json`。下表均省略 `/api/v1`。UUID 为字符串，时间为 UTC。阅读请求带 `Authorization: Bearer <EBOOK_READER_API_TOKEN>`，包括封面与断点请求。

| 方法与路径 | 请求与结果 |
| --- | --- |
| GET /health/live、/health/ready | 无需登录。存活返回 200，存储或数据库不可用时就绪检查返回 503 |
| GET /books?limit=20&offset=0&query= | 按创建时间倒序，书名或作者包含 query，limit 为 1 到 100。返回详情数组，空列表为 [] |
| GET /books/{id} | 返回下方详情。未就绪、已删除或不存在返回 404 |
| GET /books/{id}/cover | WebP，无封面时 URL 为空，直接请求返回 404 |
| GET /books/{id}/download | EPUB 或 PDF，支持 Range、If-Range、If-None-Match 和 If-Modified-Since |
| GET /books/{id}/progress | 首次阅读返回 JSON null，否则返回下方 progress |
| PUT /books/{id}/progress | 发送 progress 中的 locator 和 total_progression，返回完整 progress。以最后成功写入为准 |

```json
{
  "id":"a1774d37-bc16-4968-bf3d-dfd88ae1c2a9",
  "title":"山中手记","author":"林","description":null,"format":"epub",
  "cover_url":null,"download_url":"/api/v1/books/a1774d37-bc16-4968-bf3d-dfd88ae1c2a9/download",
  "file_size":1024000,"sha256":"fbb21a47d35cbda49f4c996bef5fa219b35bcd56987f9840e3c702a99e9d9a41",
  "updated_at":"2026-12-03T10:00:00Z",
  "progress":{
    "book_id":"a1774d37-bc16-4968-bf3d-dfd88ae1c2a9",
    "locator":{"href":"chapter/03.xhtml","type":"application/xhtml+xml","locations":{"totalProgression":0.268}},
    "total_progression":0.268,"updated_at":"2026-12-03T10:20:30Z"
  }
}
```

管理端从 `/admin/` 获取登录表单，POST 到 `/admin/login`，携带 username、password 和隐藏字段 csrf。登录后保留 Cookie，重新读取管理页的 csrf，管理 JSON 写请求使用 `X-CSRF-Token` 传递该值。表单用 csrf 字段。

| 方法与路径 | 请求与结果 |
| --- | --- |
| POST /admin/books | multipart 传 title、book_file，可选 author、cover_file。202 返回 id、title、status |
| PATCH /admin/books/{id} | JSON 可传 title、author、description。返回 id、title、status |
| POST /admin/books/{id}/retry | 202 重新排队，非失败状态返回 409 |
| DELETE /admin/books/{id} | 204 立即隐藏，异步清理 |
| GET /admin/jobs | 最近 100 条任务，含 book_id、job_type、status、attempts、last_error |

错误样例为 `{"code":"UNAUTHORIZED","detail":"阅读令牌无效","request_id":"demo"}`。可带 X-Request-ID 关联请求和日志。
