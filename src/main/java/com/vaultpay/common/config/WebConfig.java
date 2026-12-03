package com.vaultpay.common.config;

import com.vaultpay.common.audit.AuditInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AuditInterceptor auditInterceptor;

    public WebConfig(AuditInterceptor auditInterceptor) {
        this.auditInterceptor = auditInterceptor;
    }

    @Override
    public void addFormatters(org.springframework.format.FormatterRegistry registry) {
        // Without this, the documented `?format=csv` (and the controller's own default "csv") fails to
        // bind to the upper-case enum and every statement request returned 500.
        registry.addConverter(String.class, com.vaultpay.transaction.enums.StatementExportFormat.class,
                com.vaultpay.transaction.enums.StatementExportFormat::from);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(auditInterceptor)
                .addPathPatterns("/api/**");
    }
}

