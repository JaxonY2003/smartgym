package com.jaxon.smart_gym.common.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/** 本地从父项目启动时仍能找到后端 .env；文件内容继续由现有 dotenv 库加载。 */
public class LocalDotenvDirectoryPostProcessor implements EnvironmentPostProcessor, Ordered {
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        // 用户显式配置、关闭 dotenv 或指定其他文件时，保持原来的加载规则。
        if (environment.containsProperty("springdotenv.directory")
                || !environment.getProperty("springdotenv.enabled", Boolean.class, true)
                || !".env".equals(environment.getProperty("springdotenv.filename", ".env"))) return;
        Path cwd = Path.of(environment.getProperty("user.dir", System.getProperty("user.dir"))).toAbsolutePath().normalize();
        // 当前目录 .env 优先。模块目录启动、打包运行时不强行改变默认位置。
        if (Files.isRegularFile(cwd.resolve(".env"))) return;
        Path backend = cwd.resolve("smart_gym");
        if (Files.isRegularFile(backend.resolve(".env"))) {
            environment.getPropertySources().addLast(new MapPropertySource("smartGymLocalDotenvDirectory",
                    Map.of("springdotenv.directory", backend.toString())));
        }
    }

    @Override
    public int getOrder() {
        // 先读取 application.yml 中的显式选项，再在 dotenv 库执行前补充默认路径。
        return ConfigDataEnvironmentPostProcessor.ORDER + 1;
    }
}
