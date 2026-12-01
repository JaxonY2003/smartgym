# 动作与食物封面验收（2026-11-29）

## 实现范围

动作、器械、食物使用同一套上传和封面管理；每个目录条目支持一张 JPEG/PNG。管理端提供本地预览、上传进度、保存、替换、移除、关联失败复用上传结果。会员端动作库、食物库显示封面，详情可放大；缺图/坏图占位，签名到期失败最多重试一次。

新增 Flyway V35，给 exercise 与 food 增加 cover_asset_id 和外键；总 SQL 同步追加。只修改源码，不直接迁移业务数据库。重启后端后 Flyway 自动迁移，已有库不要重新执行总 SQL。继续使用现有 MinIO 配置。

## 接口与资源管理

| catalog | 上传 purpose | 会员读取 |
| --- | --- | --- |
| EXERCISES | EXERCISE_COVER | /api/v1/exercises 及 /{id} |
| EQUIPMENT | EQUIPMENT_COVER | /api/v1/equipment 及 /{id} |
| FOODS | FOOD_COVER | /api/v1/foods 及 /{id} |

上传：POST /api/v1/admin/media/images，multipart file + purpose。
绑定：PUT /api/v1/admin/catalog/{catalog}/{id}/cover，JSON {"assetId":101}。
移除：DELETE /api/v1/admin/catalog/{catalog}/{id}/cover。

三类返回 coverAssetId、coverUrl、coverUrlExpiresAt。动作 thumbnailUrl 与封面地址同步，尚未管理封面的动作兼容旧 thumbnail_url；管理封面后清空旧字段，移除不会恢复旧图。肌群不支持上传封面。

用途必须匹配目录类型，表名仅由服务端枚举选择。上传、设置、移除校验管理员权限并记审计。沿用真实图片解码、5MiB 与配置上限中较小值、单边6000及1600万像素限制。对象路径按 equipment/exercises/foods 分目录生成 UUID。

资源回收同时检查 equipment、exercise、food 的引用。超过24小时且无引用才回收；锁资源后复查引用并标记待删除，避免绑定与删除并发。关闭存储后仍支持目录查询和移除。

## 验证结果

- 后端专项及回归129项通过：图片上传、用途匹配、权限、动作和食物列表/详情/管理目录查询、替换移除、旧缩略图兼容、三类引用保护、异常补偿、配置加载、管理员操作与Agent饮食记录回归。
- 真实MinIO测试3项通过：隔离MySQL，分别验证动作/器械/食物上传、绑定、HTTP读取字节与类型、移除、清理。测试图片均已删除，不写业务数据库。
- 浏览器20项通过：动作与食物6项、器械6项、已有管理端8项。使用生产构建与模拟接口，不访问业务后端或模型。
- 前端Node测试234项通过；类型检查和生产构建通过，仍有既有大包体积提示。

## 复测命令

```shell
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml -Dtest=EquipmentMediaIntegrationTests,ImageUploadValidatorTests,MediaConfigurationTests,LocalDotenvDirectoryPostProcessorTests,FoodPortionConversionTests,AdminIntegrationTests,MealRecordPreviewIntegrationTests test
SMARTGYM_MINIO_LIVE_TEST=true /Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml -Dtest=EquipmentMediaLiveTests test
npm --prefix smart-gym-web test
npm --prefix smart-gym-web run build
```

浏览器需启动前端预览服务，并提供 Playwright。SMARTGYM_WEB_URL 可指定预览服务地址，SMARTGYM_PLAYWRIGHT_MODULE 可指定已有Playwright入口文件。

```shell
npm --prefix smart-gym-web run test:browser:catalog
npm --prefix smart-gym-web run test:browser:equipment
npm --prefix smart-gym-web run test:browser:admin
```

## 手工验收

1. 重启后端，确认Flyway V35执行完成；刷新前端。
2. 管理端基础数据切到动作/食物，选择条目上传 JPEG/PNG，保存后刷新应仍显示。
3. 替换封面、移除封面，检查会员端动作库/食物库及详情同步展示。
4. 会员只能查看封面，无法上传、绑定或移除；打开详情点击图片可放大。
