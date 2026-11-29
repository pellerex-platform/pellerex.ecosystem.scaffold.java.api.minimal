package com.pellerex.api.config;

import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * CORS wiring from the website list in {@link AppProperties#getAllowedOrigins()}. Auth, metering
 * and rate-limiting are handled at ProxyApi, not here, so the scaffold does not duplicate them.
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AppProperties appProperties;

    public WebConfig(AppProperties appProperties) {
        this.appProperties = appProperties;
    }

    /**
     * With no website listed the app registers no CORS handling, so no reply carries an origin
     * header. With websites listed, only those are allowed, with any method and any header, and
     * never credentials: Pellerex tokens travel in the Authorization header, not in cookies.
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        List<String> websites = appProperties.getAllowedOrigins();
        if (websites.isEmpty()) {
            return;
        }

        registry.addMapping("/**")
                .allowedOrigins(websites.toArray(String[]::new))
                .allowedMethods("*")
                .allowedHeaders("*");
    }
}
