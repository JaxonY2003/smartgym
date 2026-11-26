package com.jaxon.smart_gym.common.config;

import java.time.Clock;
import java.time.ZoneOffset;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration
public class TimeConfig {

    @Bean
    @Primary
    Clock utcClock() {
        return Clock.system(ZoneOffset.UTC);
    }
}
