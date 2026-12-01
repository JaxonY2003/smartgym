package com.jaxon.smart_gym.common.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import com.jaxon.smart_gym.common.storage.minio.MinioStorageConfiguration;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageProperties;

import io.minio.BucketExistsArgs;
import io.minio.MinioClient;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;

/** 只在显式开启时访问真实存储；不加载数据库、Agent 或完整业务应用。 */
@SpringBootTest(classes = MinioStorageConfiguration.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.main.banner-mode=off")
@EnabledIfEnvironmentVariable(named = "SMARTGYM_MINIO_LIVE_TEST", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MinioStorageLiveTests {

    @Autowired(required = false) ObjectStorage storage;
    @Autowired(required = false) MinioClient client;
    @Autowired(required = false) MinioStorageProperties properties;

    @Test
    void configuredAccountCanUploadReadAndDeleteATestImage() throws Exception {
        assertNotNull(storage, "MinIO 尚未启用：请在 smart_gym/.env 中设置 MINIO_ENABLED=true 并填写凭据");
        assertTrue(client.bucketExists(BucketExistsArgs.builder().bucket(properties.getBucket()).build()),
                "配置的 Bucket 不存在，请先创建 MINIO_BUCKET 指定的 Bucket");
        System.out.println("[MinIO live] Bucket 访问通过");

        byte[] image = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a0N8AAAAASUVORK5CYII=");
        String key = "connection-tests/" + UUID.randomUUID() + ".png";
        Throwable failure = null;
        boolean cleanupRequired = true;
        try {
            try (var content = new ByteArrayInputStream(image)) {
                var saved = storage.putObject(key, content, image.length, "image/png");
                assertEquals(key, saved.objectKey());
                assertEquals(properties.getBucket(), saved.bucket());
            }
            System.out.println("[MinIO live] 测试图片上传通过");

            // 不输出签名 URL 或凭据；真实 HTTP GET 校验签名及文件内容。
            URI url = URI.create(storage.presignGet(key));
            try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
                var response = http.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(20)).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, response.statusCode(), "预签名地址读取失败");
                assertArrayEquals(image, response.body(), "读取内容与上传内容不一致");
            }
            System.out.println("[MinIO live] 临时链接读取及图片内容校验通过");

            storage.deleteObject(key);
            cleanupRequired = false;
            var missing = assertThrows(ErrorResponseException.class, () -> client.statObject(
                    StatObjectArgs.builder().bucket(properties.getBucket()).object(key).build()));
            assertEquals(404, missing.response().code(), "删除后对象应不存在");
            System.out.println("[MinIO live] 删除及不存在校验通过；测试图片已清理");
        } catch (Exception | Error error) {
            failure = error;
            throw error;
        } finally {
            if (cleanupRequired) {
                try {
                    storage.deleteObject(key);
                } catch (RuntimeException cleanupError) {
                    System.err.println("[MinIO live] 自动清理失败，请手动删除本次测试对象：" + key);
                    if (failure != null) failure.addSuppressed(cleanupError);
                    else throw cleanupError;
                }
            }
        }
    }
}
