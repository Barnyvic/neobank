package com.vaultpay.common.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(prefix = "app.swagger", name = "enabled", havingValue = "true")
public class SwaggerConfig {
}
