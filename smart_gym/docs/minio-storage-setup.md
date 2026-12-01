# MinIO 基础存储接入

已实现依赖、运行配置、条件客户端及内部存储接口；动作、器械、食物封面业务已接入图片上传、真实内容校验、资源表、关联、清理和前端管理/展示。使用与验收见 `docs/acceptance/equipment-cover-acceptance-2026-11-29.md`，接口见项目接口文档 10.2.1。

## 配置

后端 SDK 使用 `http://127.0.0.1:9000`。`http://127.0.0.1:9001` 是 MinIO WebUI，仅供登录管理，不作为 SDK endpoint。后端将来在容器或其他服务器运行时，需要修改 endpoint；127.0.0.1 始终指向后端自己所在的环境。

在现有 `smart_gym/.env` 中补充以下内容，不覆盖已有数据库、模型或 JWT 配置：

```dotenv
MINIO_ENABLED=false
MINIO_ENDPOINT=http://127.0.0.1:9000
MINIO_ACCESS_KEY=replace-with-minio-access-key
MINIO_SECRET_KEY=replace-with-minio-secret-key
MINIO_BUCKET=smartgym-catalog
MINIO_REGION=us-east-1
MINIO_PRESIGNED_URL_EXPIRY=15m
MINIO_MAX_UPLOAD_SIZE=5MB
MINIO_CONNECT_TIMEOUT=5s
MINIO_READ_TIMEOUT=30s
MINIO_WRITE_TIMEOUT=30s
```

先通过 WebUI 或管理工具创建私有 bucket `smartgym-catalog`，准备具有该 bucket 对象读、写、删权限的应用账号。将 access key 和 secret key 两个占位值替换成该账号的真实凭据，确认 region 与服务端一致，再改 `MINIO_ENABLED=true` 并重启后端。真实凭据仅放本地 `.env` 或部署环境变量，`.env` 已被 Git 忽略。

默认关闭时不创建 `MinioClient` 和 `ObjectStorage` Bean，不要求提供凭据。启用后校验空凭据、占位值、endpoint、链接有效期、大小和超时；不在启动时探测网络，不自动建桶，也不修改 bucket 访问策略。创建客户端成功不表示已通过远端认证。

## 本地启动目录与配置优先级

`.env` 保存在 `smart_gym/.env`。从后端模块目录启动时使用当前目录的 `.env`；从父项目 `SpringAI` 启动且根目录没有 `.env` 时，自动选择 `smart_gym/.env`。无需复制凭据文件。

`LocalDotenvDirectoryPostProcessor` 在 YAML 配置加载后、现有 dotenv 库运行前选择本地目录，实际文件解析与配置优先级仍交由现有库处理。显式设置 `springdotenv.directory`（环境变量 `SPRINGDOTENV_DIRECTORY`）、关闭 dotenv 或指定其他文件名时，不进行自动选择。真实环境变量优先于 `.env`。

如果 `.env` 已是 `MINIO_ENABLED=true`，页面仍提示 `STORAGE_DISABLED`，先完整重启后端以加载新版路径处理，再确认运行配置中没有 `MINIO_ENABLED=false` / `SMARTGYM_STORAGE_MINIO_ENABLED=false` 覆盖。只刷新前端不会重新加载后端配置。

## 已有内部能力

| 方法 | 行为 |
| --- | --- |
| `ObjectStorage.putObject(key, stream, size, contentType)` | 上传到配置的 bucket，返回 bucket、objectKey 和 etag |
| `ObjectStorage.presignGet(key)` | 创建临时 GET 地址，默认15分钟，使用配置的 API endpoint |
| `ObjectStorage.deleteObject(key)` | 删除指定 key，不删除 bucket |

对象 key 由后端业务生成，例如 `foods/2026/11/{uuid}.jpg`；限制为ASCII字母、数字、点、下划线、横线和路径分隔符，不接受绝对路径、URL、空路径段和 `.`/`..` 跳转段。同 key 上传会覆盖对象，因此未来图片替换应生成新的 UUID key。

调用方负责关闭上传输入流，并提供真实长度。基础存储层检查长度为正且不超过配置上限；这不替代业务上传接口对实际内容大小、真实图片格式和像素数的检查；目录图片接口已补齐这些校验。基础层并不限制文件必须是图片，不可直接暴露成任意用户可调用的上传/删除/签名接口。业务服务必须先完成管理员权限、用途、文件内容校验及数据库关联；三类目录封面已经实现。

预签名地址可供浏览器临时访问私有对象，过期后需要重新生成，不要将整个 URL 永久写入数据库或日志。资源表保存 bucket 和 objectKey。签名包含主机信息，不能生成后再替换域名或端口；浏览器必须能够访问配置的 endpoint。

SDK 失败统一映射为 `STORAGE_UNAVAILABLE`（503），对外消息不包含远端错误详情。删除前应检查业务引用；当前 `MediaAssetService` 使用资源行锁与 `DELETE_PENDING` 状态阻止清理期间重新绑定，删除失败会重试。

依赖固定为 `io.minio:minio:9.0.4`，并显式引入 `com.squareup.okhttp3:okhttp-jvm:5.5.1`。后者提供 MinIO 所需的 JVM HTTP 实现。

## 验证方式

专项测试验证默认关闭、启用绑定、非法配置、离线生成读取签名、上传参数、大小/路径限制、错误转换，以及真实 SDK 对本地 S3 模拟 HTTP 服务执行签名上传和删除。测试使用虚拟凭据，不访问配置中的9000端口，不连接数据库。

```shell
mvn -Dtest=MinioStorageConfigurationTests,MinioObjectStorageTests,AgentClockConfigurationTests test
```

## 真实 MinIO 联通测试

填写本地 `.env` 并启用 `MINIO_ENABLED=true` 后，在后端目录执行：

```shell
cd /Volumes/ORICO/project/SpringAI/smart_gym
SMARTGYM_MINIO_LIVE_TEST=true /Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -Dtest=MinioStorageLiveTests test
```

如果 Maven 已加入 PATH，可以将上面的 Maven 可执行文件路径替换为 `mvn`。无需先启动完整后端；此测试只加载存储配置，沿用项目的 dotenv 加载机制读取本地配置，不连接数据库或模型。

测试依次执行：

1. 使用配置的应用账号检查 Bucket 是否存在且可访问。
2. 上传一张很小的 PNG，路径为 `connection-tests/{随机UUID}.png`。
3. 使用临时签名地址执行真实 HTTP GET，检查状态200且图片内容完全一致。
4. 删除本次测试图，再检查对象返回404。

测试不会输出凭据或临时签名 URL，也不修改已有图片。中途失败会尝试清理本次创建的对象；清理失败时仅输出该测试对象路径，便于手动清理。默认未设置 `SMARTGYM_MINIO_LIVE_TEST=true` 时跳过此测试，普通测试不会访问真实存储。

2026-11-29 实测结果：本机9000端口健康检查HTTP200；上述真实联通测试1项通过，0失败、0错误、0跳过；测试对象已删除。

如果复测失败：连接被拒绝先检查服务与API地址；Bucket不存在先创建配置的Bucket；AccessDenied检查应用账号权限；InvalidAccessKeyId或SignatureDoesNotMatch检查凭据和region。健康检查200只能证明服务可达，不能替代带凭据的完整测试。

## 器械封面使用

1. 确认 `MINIO_ENABLED=true`，本机 API 9000 可访问，桶已创建。
2. 重启后端，由 Flyway 自动执行 `V34__equipment_cover_media.sql`。已有数据库无需重新执行总建表 SQL。
3. 启动前端，管理员进入“公共目录 → 器械 → 上传封面/管理封面”。新增器械先保存基本信息，再上传封面。
4. 选择 JPEG/PNG 并保存。前端先上传资源，再绑定器械；关联临时失败会保留 assetId 以供重试。
5. 会员进入“动作库 → 健身器械”，可查看缩略图并点击放大。

器械业务真实联通测试使用临时 MySQL 测试容器和真实 MinIO，不访问业务数据库，结束时删除本次创建的图片：

```shell
cd /Volumes/ORICO/project/SpringAI/smart_gym
SMARTGYM_MINIO_LIVE_TEST=true /Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -Dtest=EquipmentMediaLiveTests test
```

未引用、上传超过 24 小时的图片可被自动回收；默认启动 60 秒后首次执行，之后每 15 分钟执行一次，每批最多 50 个。已有引用会跳过，删除失败重试。使用独立的 `mediaCleanupScheduler`，避免对象存储延迟影响 Agent 调度。清理只处理当前配置桶中的数据库资源记录，不扫描或删除桶里其他对象。


## 动作与食物封面

后端重启后 Flyway 自动执行 V35，为 exercise、food 增加 cover_asset_id，已有库不要重新执行总建表 SQL。
管理端「基础数据」的动作、器械、食物页签均提供上传、替换、移除入口。每个条目当前支持一张 JPEG/PNG 封面，限制与器械一致。
会员端在动作库和饮食管理的食物库展示图片，详情中点击图片可放大。临时地址到期加载失败时刷新一次。
清理会同时检查 equipment、exercise、food 引用，任一引用存在都保留资源。用途与绑定的目录类型必须一致。
详见 `docs/acceptance/catalog-cover-acceptance-2026-11-29.md`。
