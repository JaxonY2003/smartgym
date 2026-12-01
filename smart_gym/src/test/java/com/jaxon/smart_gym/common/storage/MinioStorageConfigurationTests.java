package com.jaxon.smart_gym.common.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.jaxon.smart_gym.common.storage.minio.MinioStorageConfiguration;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageProperties;

import io.minio.MinioClient;

class MinioStorageConfigurationTests {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(MinioStorageConfiguration.class);

    @Test
    void disabledByDefaultDoesNotRequireCredentialsOrCreateAClient() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(MinioClient.class).doesNotHaveBean(ObjectStorage.class);
        });
    }

    @Test
    void enabledClientAndReadSignatureAreCreatedWithoutConnectingToMinio() {
        // 端口 1 不运行 MinIO；启动及带显式 region 的签名不需要网络请求。
        enabled().withPropertyValues("smartgym.storage.minio.endpoint=http://127.0.0.1:1",
                "smartgym.storage.minio.presigned-url-expiry=2m").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(MinioClient.class).hasSingleBean(ObjectStorage.class);
            var properties = context.getBean(MinioStorageProperties.class);
            assertThat(properties.getBucket()).isEqualTo("smartgym-catalog");
            assertThat(properties.getMaxUploadSize().toBytes()).isEqualTo(5 * 1024 * 1024);
            URI link = URI.create(context.getBean(ObjectStorage.class).presignGet("foods/test.jpg"));
            assertThat(link.getHost()).isEqualTo("127.0.0.1");
            assertThat(link.getPort()).isEqualTo(1);
            assertThat(link.getPath()).isEqualTo("/smartgym-catalog/foods/test.jpg");
            assertThat(link.getRawQuery()).contains("X-Amz-Expires=120", "X-Amz-Signature=");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "access-key=", "secret-key=", "access-key=replace-with-minio-access-key",
            "secret-key=replace-with-minio-secret-key", "endpoint=ftp://127.0.0.1:9000",
            "endpoint=http://127.0.0.1:9000/bucket", "endpoint=http://user:pass@127.0.0.1:9000",
            "presigned-url-expiry=0s", "presigned-url-expiry=8d", "presigned-url-expiry=1500ms",
            "max-upload-size=0B", "connect-timeout=0ms", "read-timeout=-1s", "write-timeout=30d"
    })
    void enabledStorageRejectsMissingOrInvalidConfiguration(String value) {
        enabled().withPropertyValues("smartgym.storage.minio." + value)
                .run(context -> assertThat(context).hasFailed());
    }

    private ApplicationContextRunner enabled() {
        return runner.withPropertyValues("smartgym.storage.minio.enabled=true",
                "smartgym.storage.minio.access-key=local-test-access",
                "smartgym.storage.minio.secret-key=local-test-secret");
    }
}
