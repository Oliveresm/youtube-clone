package com.oliveresm.youtubeclone.config;

import com.oliveresm.youtubeclone.user.CurrentUserInterceptor;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@EnableConfigurationProperties(UploadProperties.class)
class WebConfig implements WebMvcConfigurer {

    private final CurrentUserInterceptor currentUser;

    WebConfig(CurrentUserInterceptor currentUser) {
        this.currentUser = currentUser;
    }

    @Bean
    static Clock clock() {
        return Clock.systemUTC();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(currentUser);
    }
}
