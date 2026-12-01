package com.jaxon.smart_gym.common.storage;

import java.io.InputStream;

/** 内部存储能力，不直接对 HTTP 暴露；调用方负责业务权限、图片内容校验及资源关联。 */
public interface ObjectStorage {

    /** objectKey 由服务端生成；调用方负责关闭输入流。相同 key 会覆盖旧对象。 */
    StoredObject putObject(String objectKey, InputStream content, long size, String contentType);

    /** 临时链接按配置的有效期生成，不能作为永久 URL 写入数据库。 */
    String presignGet(String objectKey);

    /** 调用方应先确认对象已不被业务引用。 */
    void deleteObject(String objectKey);

    record StoredObject(String bucket, String objectKey, String etag) {}
}
