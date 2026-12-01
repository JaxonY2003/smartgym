package com.jaxon.smart_gym.common.storage.minio;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

import lombok.Getter;
import lombok.Setter;

/** 不生成 toString，避免访问密钥出现在配置日志中。 */
@Getter
@Setter
@ConfigurationProperties("smartgym.storage.minio")
public class MinioStorageProperties {
    private boolean enabled;
    private String endpoint = "http://127.0.0.1:9000";
    private String accessKey;
    private String secretKey;
    private String bucket = "smartgym-catalog";
    private String region = "us-east-1";
    private Duration presignedUrlExpiry = Duration.ofMinutes(15);
    private DataSize maxUploadSize = DataSize.ofMegabytes(5);
    private Duration connectTimeout = Duration.ofSeconds(5);
    private Duration readTimeout = Duration.ofSeconds(30);
    private Duration writeTimeout = Duration.ofSeconds(30);
}
