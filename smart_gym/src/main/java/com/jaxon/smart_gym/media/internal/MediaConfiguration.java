package com.jaxon.smart_gym.media.internal;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageProperties;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(MinioStorageProperties.class)
public class MediaConfiguration {
    // MinIO 超时不应阻塞 Agent 的调度。默认任务与文件清理使用独立线程池。
    @Bean(name = "taskScheduler")
    @ConditionalOnMissingBean(name = "taskScheduler")
    public ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("smartgym-scheduled-");
        return scheduler;
    }

    @Bean(name = "mediaCleanupScheduler")
    public ThreadPoolTaskScheduler mediaCleanupScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("media-cleanup-");
        return scheduler;
    }
}
