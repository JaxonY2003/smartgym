package com.jaxon.smart_gym.common.storage.minio;

import java.io.InputStream;
import java.util.Arrays;

import org.springframework.http.HttpStatus;
import org.springframework.util.Assert;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.storage.ObjectStorage;

import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.MinioException;
import io.minio.Http.Method;

public class MinioObjectStorage implements ObjectStorage {
    private final MinioClient client;
    private final String bucket;
    private final long maxUploadBytes;
    private final int expirySeconds;

    public MinioObjectStorage(MinioClient client, MinioStorageProperties properties) {
        this.client = client;
        this.bucket = properties.getBucket();
        this.maxUploadBytes = properties.getMaxUploadSize().toBytes();
        this.expirySeconds = Math.toIntExact(properties.getPresignedUrlExpiry().toSeconds());
    }

    @Override
    public StoredObject putObject(String objectKey, InputStream content, long size, String contentType) {
        validateKey(objectKey);
        Assert.notNull(content, "上传内容不能为空");
        Assert.isTrue(size > 0 && size <= maxUploadBytes, "上传大小必须大于 0 且不超过配置上限");
        Assert.hasText(contentType, "Content-Type 不能为空");
        try {
            var response = client.putObject(PutObjectArgs.builder()
                    .bucket(bucket).object(objectKey).stream(content, size, -1L)
                    .contentType(contentType).build());
            return new StoredObject(bucket, objectKey, response.etag());
        } catch (MinioException error) {
            throw unavailable(error);
        }
    }

    @Override
    public String presignGet(String objectKey) {
        validateKey(objectKey);
        try {
            return client.getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET).bucket(bucket).object(objectKey).expiry(expirySeconds).build());
        } catch (MinioException error) {
            throw unavailable(error);
        }
    }

    @Override
    public void deleteObject(String objectKey) {
        validateKey(objectKey);
        try {
            client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(objectKey).build());
        } catch (MinioException error) {
            throw unavailable(error);
        }
    }

    private static void validateKey(String key) {
        Assert.isTrue(key != null && key.length() <= 512
                && key.matches("[A-Za-z0-9][A-Za-z0-9._/-]*")
                && Arrays.stream(key.split("/", -1)).noneMatch(part -> part.isEmpty()
                        || part.equals(".") || part.equals("..")),
                "对象 key 必须为服务端生成的相对路径，不能包含空段或路径跳转");
    }

    private static BusinessException unavailable(MinioException cause) {
        var error = new BusinessException("STORAGE_UNAVAILABLE", "文件存储暂时不可用，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);
        error.initCause(cause);
        return error;
    }
}
