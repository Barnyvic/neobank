package com.vaultpay.common.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.swagger")
@Getter
@Setter
public class SwaggerProperties {

    private boolean enabled = true;
}
