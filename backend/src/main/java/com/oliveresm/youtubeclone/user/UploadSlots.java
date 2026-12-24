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

    /** Whether the admin has not blocked the uploads of this account. */
    public boolean canUpload(UUID userId) {
        return jdbc.sql("SELECT can_upload FROM users WHERE id = :id")
                .param("id", userId)
                .query(Boolean.class)
                .single();
    }

    /**
     * Blocks or unblocks the uploads of an account.
     *
     * @return false if the user does not exist
     */
    public boolean setCanUpload(UUID userId, boolean canUpload) {
        return jdbc.sql("UPDATE users SET can_upload = :canUpload WHERE id = :id")
                .param("canUpload", canUpload)
                .param("id", userId)
                .update() == 1;
    }

    /** For display only: it can change right after. */
    Usage usage(UUID userId) {
        return jdbc.sql("SELECT can_upload, upload_slots_used AS slots_used FROM users WHERE id = :id")
                .param("id", userId)
                .query(Usage.class)
                .single();
    }

    /**
     * Locks the user until the end of the transaction, so the reservations of one account run one at a time. The
     * caller must hold no counter.
     *
     * @return the same as {@link #canUpload}
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lock(UUID userId) {
        // The weakest lock that excludes another reservation or a release. It does not block foreign keys
        return jdbc.sql("SELECT can_upload FROM users WHERE id = :id FOR NO KEY UPDATE")
                .param("id", userId)
                .query(Boolean.class)
                .single();
    }

    /** @return false if no slot was left */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean take(UUID userId, int slotsPerAccount) {
        return jdbc.sql("""
                        UPDATE users SET upload_slots_used = upload_slots_used + 1
                         WHERE id = :id AND can_upload AND upload_slots_used < :max
                        """)
                .param("id", userId)
                .param("max", slotsPerAccount)
                .update() == 1;
    }

    /** Returns one slot. Locks the user, so the caller must already hold the video and no counter. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(UUID userId) {
        jdbc.sql("UPDATE users SET upload_slots_used = upload_slots_used - 1 WHERE id = :id")
                .param("id", userId)
                .update();
    }

    record Usage(boolean canUpload, int slotsUsed) {}
}
