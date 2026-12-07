package com.meme.vwallet.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables scheduled background maintenance tasks unless explicitly disabled (e.g. in isolated tests).
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(value = "vwallet.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
