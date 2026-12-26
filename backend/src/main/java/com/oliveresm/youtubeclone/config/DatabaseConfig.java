package com.oliveresm.youtubeclone.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
class DatabaseConfig {

    /** Runs before any bean exists. Otherwise Flyway could connect first and fail with an unclear error. */
    @Bean
    static BeanFactoryPostProcessor databasePropertiesCheck(Environment environment) {
        return beans -> Binder.get(environment).bindOrCreate("spring.datasource", DatabaseProperties.class);
    }
}
