package com.harrystation.ingest.config;

import com.harrystation.ingest.audit.AdminAuditInterceptor;
import com.harrystation.ingest.auth.AdminAuthInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AdminAuthInterceptor adminAuthInterceptor;
    private final AdminAuditInterceptor adminAuditInterceptor;

    public WebConfig(
        AdminAuthInterceptor adminAuthInterceptor,
        AdminAuditInterceptor adminAuditInterceptor
    ) {
        this.adminAuthInterceptor = adminAuthInterceptor;
        this.adminAuditInterceptor = adminAuditInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(adminAuthInterceptor)
            .addPathPatterns("/api/admin/**", "/api/me/**", "/api/auth/me", "/api/auth/change-password");
        registry.addInterceptor(adminAuditInterceptor)
            .addPathPatterns("/api/admin/**", "/api/me/**");
    }
}
