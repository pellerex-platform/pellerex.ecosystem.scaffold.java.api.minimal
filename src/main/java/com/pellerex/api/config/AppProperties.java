package com.pellerex.api.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Strongly-typed, boot-validated application configuration (JV-D21).
 *
 * <p>{@code @Validated} makes startup <strong>fail fast</strong> on any Bean Validation constraint
 * placed on a value here: if a required value is missing or invalid the context refuses to start,
 * so a misconfigured pod never reports healthy. Values come from {@code application-{profile}.yml}
 * (profile selected by {@code SPRING_PROFILES_ACTIVE} per environment), and an environment
 * variable wins over the files.
 */
@Validated
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    /**
     * The websites a browser may call this app from (CORS), written comma-separated in the
     * settings. Empty by default: the app then registers no CORS handling and sends no origin
     * headers.
     */
    private List<String> allowedOrigins = List.of();

    public List<String> getAllowedOrigins() {
        return allowedOrigins;
    }

    public void setAllowedOrigins(List<String> allowedOrigins) {
        this.allowedOrigins = allowedOrigins;
    }
}
