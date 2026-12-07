package com.meme.vwallet.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Kích hoạt cơ chế chạy tác vụ nền định kỳ (@Scheduled), có thể tắt qua cờ cấu hình khi chạy test cô lập.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(value = "vwallet.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
