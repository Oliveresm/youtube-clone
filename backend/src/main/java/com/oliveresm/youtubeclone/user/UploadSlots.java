package com.oliveresm.youtubeclone.user;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Upload slots of an account (docs/limits-and-abuse.md). */
@Component
public class UploadSlots {

    private final JdbcClient jdbc;

    UploadSlots(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns one slot. Locks the user, so the caller must already hold the video and no counter. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(UUID userId) {
        jdbc.sql("UPDATE users SET upload_slots_used = upload_slots_used - 1 WHERE id = :id")
                .param("id", userId)
                .update();
    }
}
