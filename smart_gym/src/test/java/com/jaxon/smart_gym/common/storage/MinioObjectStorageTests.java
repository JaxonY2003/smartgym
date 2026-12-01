package com.jaxon.smart_gym.common.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentLinkedQueue;

import com.sun.net.httpserver.HttpServer;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageConfiguration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.storage.minio.MinioObjectStorage;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageProperties;

import io.minio.GetPresignedObjectUrlArgs;
import io.minio.Http.Method;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.MinioException;

class MinioObjectStorageTests {
    private final MinioClient client = mock(MinioClient.class);
    private final ObjectStorage storage = new MinioObjectStorage(client, new MinioStorageProperties());
    private static final String KEY = "foods/2026/11/server-generated-id.jpg";

    @Test
    void uploadsToConfiguredBucketWithExactKeySizeAndContentType() throws Exception {
        var response = mock(ObjectWriteResponse.class);
        when(response.etag()).thenReturn("test-etag");
        when(client.putObject(any())).thenReturn(response);
        var saved = storage.putObject(KEY, new ByteArrayInputStream(new byte[4]), 4, "image/jpeg");
        var args = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(client).putObject(args.capture());
        assertEquals("smartgym-catalog", args.getValue().bucket());
        assertEquals(KEY, args.getValue().object());
        assertEquals(4, args.getValue().objectSize());
        assertEquals("image/jpeg", args.getValue().contentType().toString());
        assertEquals(new ObjectStorage.StoredObject("smartgym-catalog", KEY, "test-etag"), saved);
        verifyNoMoreInteractions(client);
    }

    @Test
    void signsOnlyGetWithConfiguredExpiry() throws Exception {
        when(client.getPresignedObjectUrl(any())).thenReturn("temporary-read-link");
        assertEquals("temporary-read-link", storage.presignGet(KEY));
        var args = ArgumentCaptor.forClass(GetPresignedObjectUrlArgs.class);
        verify(client).getPresignedObjectUrl(args.capture());
        assertEquals(Method.GET, args.getValue().method());
        assertEquals(900, args.getValue().expiry());
        assertEquals("smartgym-catalog", args.getValue().bucket());
        assertEquals(KEY, args.getValue().object());
        verifyNoMoreInteractions(client);
    }

    @Test
    void deleteTouchesOnlySpecifiedObject() throws Exception {
        storage.deleteObject(KEY);
        var args = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).removeObject(args.capture());
        assertEquals("smartgym-catalog", args.getValue().bucket());
        assertEquals(KEY, args.getValue().object());
        verifyNoMoreInteractions(client);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"/foods/a.jpg", "foods/../a.jpg", "foods/./a.jpg", "foods//a.jpg",
            "foods/a.jpg/", "http://example.com/a.jpg", "foods/a.jpg?token=1", "foods/a\\b.jpg"})
    void invalidKeysNeverReachStorage(String key) {
        assertThrows(IllegalArgumentException.class, () -> storage.presignGet(key));
        assertThrows(IllegalArgumentException.class, () -> storage.deleteObject(key));
        assertThrows(IllegalArgumentException.class, () -> storage.putObject(key, new ByteArrayInputStream(new byte[1]), 1, "image/png"));
        verifyNoInteractions(client);
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 5242881})
    void invalidUploadSizeNeverReachesStorage(long size) {
        assertThrows(IllegalArgumentException.class,
                () -> storage.putObject(KEY, new ByteArrayInputStream(new byte[1]), size, "image/png"));
        verifyNoInteractions(client);
    }

    @Test
    void realSdkCanUploadAndDeleteAgainstLocalS3Stub() throws Exception {
        var requests = new ConcurrentLinkedQueue<String>();
        var bodies = new ConcurrentLinkedQueue<byte[]>();
        var signed = new ConcurrentLinkedQueue<Boolean>();
        byte[] content = new byte[] {1, 2, 3, 4};
        String etag = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(content));
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
                bodies.add(exchange.getRequestBody().readAllBytes());
                String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                signed.add(authorization != null && authorization.startsWith("AWS4-HMAC-SHA256 "));
                exchange.getResponseHeaders().set("ETag", "\"" + etag + "\"");
                exchange.sendResponseHeaders(exchange.getRequestMethod().equals("DELETE") ? 204 : 200, -1);
            } finally {
                exchange.close();
            }
        });
        server.start();
        var properties = new MinioStorageProperties();
        properties.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setAccessKey("local-test-access");
        properties.setSecretKey("local-test-secret");
        try (var realClient = new MinioStorageConfiguration().minioClient(properties)) {
            var realStorage = new MinioObjectStorage(realClient, properties);
            var saved = realStorage.putObject(KEY, new ByteArrayInputStream(content), content.length, "image/jpeg");
            assertEquals(etag, saved.etag());
            realStorage.deleteObject(KEY);
            assertEquals(java.util.List.of("PUT /smartgym-catalog/" + KEY, "DELETE /smartgym-catalog/" + KEY),
                    java.util.List.copyOf(requests));
            assertArrayEquals(content, bodies.peek());
            assertEquals(java.util.List.of(true, true), java.util.List.copyOf(signed));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sdkFailuresUseSanitizedBusinessErrorForEachOperation() throws Exception {
        var cause = new MinioException("remote details must not appear in API messages");
        when(client.putObject(any())).thenThrow(cause);
        when(client.getPresignedObjectUrl(any())).thenThrow(cause);
        doThrow(cause).when(client).removeObject(any());
        var errors = new BusinessException[] {
                assertThrows(BusinessException.class, () -> storage.putObject(KEY, new ByteArrayInputStream(new byte[1]), 1, "image/png")),
                assertThrows(BusinessException.class, () -> storage.presignGet(KEY)),
                assertThrows(BusinessException.class, () -> storage.deleteObject(KEY))
        };
        for (var error : errors) {
            assertEquals("STORAGE_UNAVAILABLE", error.getCode());
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatus());
            assertFalse(error.getMessage().contains("remote details"));
            assertSame(cause, error.getCause());
        }
    }
}
