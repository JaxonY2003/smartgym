package com.jaxon.smart_gym.media.internal;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import com.jaxon.smart_gym.common.storage.ObjectStorage;
import com.jaxon.smart_gym.common.storage.minio.*;

class MediaConfigurationTests {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(MediaConfiguration.class, MinioStorageConfiguration.class);
    @Test void disabledStorageStillProvidesPropertiesAndIndependentSchedulers() {
        runner.run(context -> {
            assertNull(context.getStartupFailure());
            assertEquals(1, context.getBeansOfType(MinioStorageProperties.class).size());
            assertTrue(context.getBeansOfType(ObjectStorage.class).isEmpty());
            assertNotSame(context.getBean("taskScheduler"), context.getBean("mediaCleanupScheduler"));
            assertEquals("media-cleanup-", context.getBean("mediaCleanupScheduler", ThreadPoolTaskScheduler.class).getThreadNamePrefix());
        });
    }
    @Test void bothConfigurationsBindOnePropertiesBeanWhenEnabled() {
        runner.withPropertyValues("smartgym.storage.minio.enabled=true", "smartgym.storage.minio.endpoint=http://127.0.0.1:1",
                "smartgym.storage.minio.access-key=test-access", "smartgym.storage.minio.secret-key=test-secret")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(1, context.getBeansOfType(MinioStorageProperties.class).size());
                    assertEquals(1, context.getBeansOfType(ObjectStorage.class).size());
                });
    }
}
