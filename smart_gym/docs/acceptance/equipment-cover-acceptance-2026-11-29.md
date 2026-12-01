# 器械封面图片验收（2026-11-29）

## 范围与使用入口

针对 `equipment` 器械类型提供单张封面，沿用私有 MinIO 桶。管理员在“公共目录 → 器械”上传、替换、移除；会员在“动作库 → 健身器械”查看缩略图和放大图。新建器械后再管理封面。暂不包含 `gym_equipment` 单台设备实拍、动作图片和食物图片。

本次只修改源码和文档，不部署，不直接修改业务数据库。启动新版后端后，Flyway 自动执行 V34。已有数据库不应重新执行总建表 SQL。旧器械封面为 NULL，按占位图展示。

## 数据与接口

- `V34__equipment_cover_media.sql` 新增 `media_asset`，并新增 `equipment.cover_asset_id` 与外键；总建表 SQL 同步追加 V34。
- `POST /api/v1/admin/media/images`：multipart `file` + `purpose=EQUIPMENT_COVER`，201 返回 assetId、类型、大小、尺寸、临时预览地址及到期时间。
- `PUT /api/v1/admin/catalog/EQUIPMENT/{id}/cover`：JSON `{ "assetId": 101 }`，返回封面信息。
- `DELETE /api/v1/admin/catalog/EQUIPMENT/{id}/cover`：移除关联，返回空封面字段。
- 器械列表、详情与管理目录响应增加 `coverAssetId`、`coverUrl`、`coverUrlExpiresAt`。批量查询关联资源，避免逐条查询数据库。
- 上传、设置/替换、移除写入管理员审计。写操作重新校验实际角色，禁止普通会员上传。

完整请求、响应和错误码见项目接口文档 10.2.1。

## 文件与生命周期

- JPEG/PNG，按真实格式识别和解码；不依赖扩展名和客户端 MIME。
- 最大文件大小为 5MiB 与配置上限中较小者；单边不超过 6000 像素，总像素不超过 1600 万。multipart 文件上限 5MB，请求上限 6MB。
- 后端生成 UUID 对象路径。数据库只保存 bucket/objectKey，不持久化预签名 URL，不记录凭据或完整签名地址。
- 上传前登记 UPLOADING，上传完成并再次通过管理员检查后改为 READY。上传结果不确定、进程退出等情况下仍有记录可清理。
- 切换封面先提交新关联。上传或关联失败不改变旧关联。浏览器关联临时失败保留 assetId，不重复上传；资源已失效时支持重新上传。
- 清理只处理当前桶中的资源记录：无引用且超过 24 小时的 READY/UPLOADING，或待删除记录。默认启动 60 秒后运行，之后每 15 分钟运行，每批 50 个。
- 清理先锁资源、复查引用、提交 DELETE_PENDING，再调用存储删除，最后标记 DELETED。绑定同样锁资源且只接受 READY，防止清理与绑定并发。删除失败保留待删状态重试。
- 文件清理使用独立调度线程，不占用 Agent 的默认调度线程。
- 存储关闭不影响目录基本查询和移除关联；已存在的资源 ID 保留，图片地址为空。前端提供缺图、坏图占位；到期加载失败时至多刷新一次签名。

## 自动化验证结果

| 验证 | 结果 |
| --- | --- |
| 后端专项回归 | 57 项通过；真实 MinIO 用例在默认执行中跳过 1 项 |
| 器械真实联通测试 | 单独开启后 1 项通过：隔离 MySQL + 真实 MinIO，校验上传、绑定、HTTP 读取字节/类型、移除与清理 |
| 前端 Node 测试 | 234 项通过 |
| 器械封面浏览器验收 | 6 项通过 |
| 已有管理端浏览器回归 | 8 项通过 |
| 前端类型检查与生产构建 | 通过 |
| git diff --check | 通过 |

后端覆盖：匿名/会员拒绝写入、用途和参数校验、真实图片识别、空/伪装/损坏图片拒绝、字节与像素限制、上传/关联/查询/替换/移除、审计、非法资源保留旧图、存储关闭、清理保留被引用/近期图片、删除失败重试、远端删除进行中拒绝并发绑定、上传超时补偿、管理员上传途中被撤权、调度配置与存储条件配置。

浏览器覆盖：选择文件本地预览且不上传，保存后刷新恢复，移除占位，上传失败重试，关联失败复用 assetId，取消保留原图，前端格式/大小校验，会员查看与大图预览，过期签名刷新一次，普通坏图直接占位。使用模拟业务接口；真实存储由后端真实联通测试验证。

## 复测命令

后端在项目根目录：

```shell
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -f smart_gym/pom.xml -Dtest=ImageUploadValidatorTests,MediaConfigurationTests,EquipmentMediaIntegrationTests,EquipmentMediaLiveTests,AdminIntegrationTests,MinioStorageConfigurationTests,MinioObjectStorageTests test
```

真实联通（需要 Docker 和已配置的 MinIO）：

```shell
SMARTGYM_MINIO_LIVE_TEST=true /Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -f smart_gym/pom.xml -Dtest=EquipmentMediaLiveTests test
```

前端：

```shell
npm --prefix smart-gym-web test
npm --prefix smart-gym-web run build
```

浏览器测试需要可访问的前端预览服务器与 Playwright。可用环境变量 `SMARTGYM_WEB_URL` 指定前端地址、`SMARTGYM_PLAYWRIGHT_MODULE` 指定已安装 Playwright 的入口文件；默认地址为 127.0.0.1:5173。

```shell
npm --prefix smart-gym-web run test:browser:equipment
npm --prefix smart-gym-web run test:browser:admin
```

测试使用随机对象路径并完成清理；不会连接模型或向业务数据库写测试数据。
