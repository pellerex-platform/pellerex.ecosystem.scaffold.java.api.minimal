package com.pellerex.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.pellerex.api.config.AppProperties;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/** J3 / JV-D21: the website list binds from the settings the template ships (empty in every
 *  environment) and from the APP_ALLOWED_ORIGINS environment variable, which wins over them. */
class AppPropertiesTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(TestConfig.class);

    /** The settings files the template ships, read the way the app reads them at start-up. */
    private final ApplicationContextRunner runnerWithTheShippedSettings =
            runner.withInitializer(new ConfigDataApplicationContextInitializer());

    @ParameterizedTest
    @ValueSource(strings = {"default", "production", "staging", "qualityassurance"})
    void bindWebsiteList_IsEmpty_WhenTheAppRunsWithTheShippedSettings(String profile) {
        runnerWithTheShippedSettings.withPropertyValues("spring.profiles.active=" + profile)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(AppProperties.class).getAllowedOrigins()).isEmpty();
                });
    }

    @Test
    void bindWebsiteList_IsEmpty_WhenNoSettingNamesIt() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(AppProperties.class).getAllowedOrigins()).isEmpty();
        });
    }

    @Test
    void bindWebsiteList_HoldsEachWebsite_WhenTheSettingListsThemCommaSeparated() {
        runner.withPropertyValues("app.allowed-origins=https://www.example.com, https://admin.example.com")
                .run(context -> assertThat(context.getBean(AppProperties.class).getAllowedOrigins())
                        .containsExactly("https://www.example.com", "https://admin.example.com"));
    }

    /** The chart's env list sets APP_ALLOWED_ORIGINS; Spring reads it as app.allowed-origins and
     *  it wins over the production settings file. */
    @Test
    void bindWebsiteList_HoldsTheWebsite_WhenTheEnvironmentVariableSetsItOverTheProductionSettings() {
        Map<String, Object> environment = Map.of("APP_ALLOWED_ORIGINS", "https://www.example.com");

        // Spring reads a source as environment variables (APP_ALLOWED_ORIGINS for
        // app.allowed-origins) only when its name ends in -systemEnvironment, as the real one does
        runnerWithTheShippedSettings.withPropertyValues("spring.profiles.active=production")
                .withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                        new SystemEnvironmentPropertySource("test-systemEnvironment", environment)))
                .run(context -> assertThat(context.getBean(AppProperties.class).getAllowedOrigins())
                        .containsExactly("https://www.example.com"));
    }

    @Configuration
    @EnableConfigurationProperties(AppProperties.class)
    static class TestConfig {
    }
}
