package com.jaxon.smart_gym.common.config;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;
import me.paulschwarz.springdotenv.springboot.Boot4DotenvEnvironmentPostProcessor;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageProperties;

class LocalDotenvDirectoryPostProcessorTests {
    @TempDir Path root;
    final LocalDotenvDirectoryPostProcessor processor = new LocalDotenvDirectoryPostProcessor();

    @Test void rootLaunchLoadsModuleEnvThroughActualDotenvLibraryAndBindsMinio() throws Exception {
        Path backend = Files.createDirectory(root.resolve("smart_gym"));
        Files.writeString(backend.resolve(".env"), "MINIO_ENABLED=true\nMINIO_ACCESS_KEY=fixture-access\nMINIO_SECRET_KEY=fixture-secret\n");
        var env = environment(root);
        load(env);
        assertEquals(backend.toString(), env.getProperty("springdotenv.directory"));
        var properties = Binder.get(env).bind("smartgym.storage.minio", MinioStorageProperties.class).get();
        assertTrue(properties.isEnabled());
        assertEquals("fixture-access", properties.getAccessKey());
    }

    @Test void actualBootStartupLoadsModuleEnvBeforeMinioConditionIsEvaluated() throws Exception {
        Path backend = Files.createDirectory(root.resolve("smart_gym"));
        Files.writeString(backend.resolve(".env"), """
                MINIO_ENABLED=true
                MINIO_ENDPOINT=http://127.0.0.1:1
                MINIO_ACCESS_KEY=fixture-access
                MINIO_SECRET_KEY=fixture-secret
                """);
        try (var context = new org.springframework.boot.builder.SpringApplicationBuilder(
                com.jaxon.smart_gym.media.internal.MediaConfiguration.class,
                com.jaxon.smart_gym.common.storage.minio.MinioStorageConfiguration.class)
                .web(org.springframework.boot.WebApplicationType.NONE)
                .bannerMode(org.springframework.boot.Banner.Mode.OFF).logStartupInfo(false)
                .run("--user.dir=" + root, "--spring.config.location=optional:classpath:/application.yml")) {
            assertTrue(context.getBean(MinioStorageProperties.class).isEnabled());
            assertEquals(1, context.getBeansOfType(com.jaxon.smart_gym.common.storage.ObjectStorage.class).size());
            assertEquals("http://127.0.0.1:1", context.getBean(MinioStorageProperties.class).getEndpoint());
        }
    }

    @Test void currentDirectoryEnvHasPriorityOverModuleEnv() throws Exception {
        Files.writeString(root.resolve(".env"), "MINIO_ENABLED=false\n");
        Path backend = Files.createDirectory(root.resolve("smart_gym"));
        Files.writeString(backend.resolve(".env"), "MINIO_ENABLED=true\n");
        var env = environment(root);
        processor.postProcessEnvironment(env, new SpringApplication());
        assertNull(env.getProperty("springdotenv.directory"));
    }

    @Test void moduleLaunchUsesActualLibraryDefaultAndLoadsItsEnv() throws Exception {
        Files.writeString(root.resolve(".env"), "MINIO_ENABLED=true\n");
        var env = environment(root);
        processor.postProcessEnvironment(env, new SpringApplication());
        assertNull(env.getProperty("springdotenv.directory"));
        // 不修改 JVM user.dir；给库显式传递与真实模块启动等价的目录来读取测试文件。
        env.setProperty("springdotenv.directory", root.toString());
        new Boot4DotenvEnvironmentPostProcessor().postProcessEnvironment(env, new SpringApplication());
        assertEquals("true", env.getProperty("MINIO_ENABLED"));
    }

    @Test void explicitDirectoryIsPreservedAndUsed() throws Exception {
        Path explicit = Files.createDirectory(root.resolve("explicit"));
        Files.writeString(explicit.resolve(".env"), "MINIO_ENABLED=true\n");
        var env = environment(root).withProperty("springdotenv.directory", explicit.toString());
        load(env);
        assertEquals(explicit.toString(), env.getProperty("springdotenv.directory"));
        assertEquals("true", env.getProperty("MINIO_ENABLED"));
    }

    @Test void systemEnvironmentOverridesDotenvSwitch() throws Exception {
        Path backend = Files.createDirectory(root.resolve("smart_gym"));
        Files.writeString(backend.resolve(".env"), "MINIO_ENABLED=true\n");
        var env = environment(root);
        env.getPropertySources().addFirst(new MapPropertySource("systemEnvironment", Map.of("MINIO_ENABLED", "false")));
        load(env);
        assertFalse(Binder.get(env).bind("smartgym.storage.minio", MinioStorageProperties.class).get().isEnabled());
    }

    @Test void disabledCustomFilenameAndAbsentFileDoNotTriggerFallback() throws Exception {
        Path backend = Files.createDirectory(root.resolve("smart_gym"));
        Files.writeString(backend.resolve(".env"), "MINIO_ENABLED=true\n");
        var disabled = environment(root).withProperty("springdotenv.enabled", "false");
        processor.postProcessEnvironment(disabled, new SpringApplication());
        assertNull(disabled.getProperty("springdotenv.directory"));
        var custom = environment(root).withProperty("springdotenv.filename", ".env.custom");
        processor.postProcessEnvironment(custom, new SpringApplication());
        assertNull(custom.getProperty("springdotenv.directory"));
        Files.delete(backend.resolve(".env"));
        var absent = environment(root);
        processor.postProcessEnvironment(absent, new SpringApplication());
        assertNull(absent.getProperty("springdotenv.directory"));
    }

    @Test void processorIsRegisteredForRealSpringBootStartup() {
        assertTrue(SpringFactoriesLoader.loadFactoryNames(org.springframework.boot.EnvironmentPostProcessor.class, getClass().getClassLoader())
                .contains(LocalDotenvDirectoryPostProcessor.class.getName()));
    }

    private MockEnvironment environment(Path cwd) {
        return new MockEnvironment().withProperty("user.dir", cwd.toString())
                .withProperty("smartgym.storage.minio.enabled", "${MINIO_ENABLED:false}")
                .withProperty("smartgym.storage.minio.access-key", "${MINIO_ACCESS_KEY:}")
                .withProperty("smartgym.storage.minio.secret-key", "${MINIO_SECRET_KEY:}");
    }
    private void load(MockEnvironment env) {
        processor.postProcessEnvironment(env, new SpringApplication());
        new Boot4DotenvEnvironmentPostProcessor().postProcessEnvironment(env, new SpringApplication());
    }
}
