package com.oliveresm.youtubeclone.usage;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Runtime switches that the admin changes without a deployment. */
@Component
public class AppSettings {

    private final JdbcClient jdbc;

    AppSettings(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean uploadsEnabled() {
        return jdbc.sql("SELECT uploads_enabled FROM app_settings").query(Boolean.class).single();
    }
}
