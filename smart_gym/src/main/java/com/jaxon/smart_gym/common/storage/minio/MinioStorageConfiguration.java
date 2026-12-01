package com.jaxon.smart_gym.common.storage.minio;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import com.jaxon.smart_gym.common.storage.ObjectStorage;

import io.minio.MinioClient;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "smartgym.storage.minio", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(MinioStorageProperties.class)
public class MinioStorageConfiguration {

    @Bean(destroyMethod = "close")
    public MinioClient minioClient(MinioStorageProperties properties) {
        validate(properties);
        MinioClient client = MinioClient.builder()
                .endpoint(properties.getEndpoint())
                .credentials(properties.getAccessKey(), properties.getSecretKey())
                .region(properties.getRegion())
                .build();
        client.setTimeout(properties.getConnectTimeout().toMillis(),
                properties.getWriteTimeout().toMillis(), properties.getReadTimeout().toMillis());
        // 不在启动时连接、建桶或变更访问策略。
        return client;
    }

    @Bean
    public ObjectStorage objectStorage(MinioClient client, MinioStorageProperties properties) {
        return new MinioObjectStorage(client, properties);
    }

    private static void validate(MinioStorageProperties properties) {
        Assert.hasText(properties.getEndpoint(), "MinIO endpoint 不能为空");
        URI endpoint = URI.create(properties.getEndpoint());
        Assert.isTrue(("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))
                && endpoint.getHost() != null && endpoint.getUserInfo() == null
                && endpoint.getQuery() == null && endpoint.getFragment() == null
                && (!StringUtils.hasText(endpoint.getPath()) || "/".equals(endpoint.getPath())),
                "MinIO endpoint 必须为不含凭据、路径及查询参数的 HTTP(S) API 地址");
        validateCredential(properties.getAccessKey(), "MINIO_ACCESS_KEY");
        validateCredential(properties.getSecretKey(), "MINIO_SECRET_KEY");
        Assert.hasText(properties.getBucket(), "MINIO_BUCKET 不能为空");
        Assert.hasText(properties.getRegion(), "MINIO_REGION 不能为空");
        Duration expiry = properties.getPresignedUrlExpiry();
        Assert.isTrue(expiry != null && expiry.getNano() == 0 && expiry.getSeconds() >= 1
                && expiry.getSeconds() <= 604800, "MinIO 链接有效期必须为 1 秒到 7 天的整秒时长");
        Assert.isTrue(properties.getMaxUploadSize() != null && properties.getMaxUploadSize().toBytes() > 0,
                "MinIO 上传大小限制必须大于 0");
        validateTimeout(properties.getConnectTimeout());
        validateTimeout(properties.getReadTimeout());
        validateTimeout(properties.getWriteTimeout());
    }

    private static void validateCredential(String value, String name) {
        Assert.isTrue(StringUtils.hasText(value) && !value.startsWith("replace-with-"),
                "启用 MinIO 前请填写 " + name + "，不能使用占位值");
    }

    private static void validateTimeout(Duration timeout) {
        Assert.isTrue(timeout != null && !timeout.isNegative()
                && timeout.compareTo(Duration.ofMillis(1)) >= 0
                && timeout.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) <= 0,
                "MinIO 超时必须在 1ms 到 2147483647ms 之间");
    }
}
