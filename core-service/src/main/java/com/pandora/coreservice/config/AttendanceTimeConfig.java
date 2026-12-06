package com.pandora.coreservice.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

@Configuration(proxyBeanMethods = false)
public class AttendanceTimeConfig {

    @Bean
    Clock attendanceClock() {
        return Clock.system(ZoneId.of("Asia/Ho_Chi_Minh"));
    }
}