package com.oliveresm.youtubeclone.user;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class UserAccounts {

    private static final String DEFAULT_NAME = "Usuario";
    private static final int MAX_NAME_LENGTH = 100;

    private final JdbcClient jdbc;

    UserAccounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Must run outside a transaction: each statement commits on its own, so a rejected request keeps its user, and
     * the last read sees a row that a simultaneous request has just created.
     *
     * @param name claim of the token, null if missing
     * @param picture claim of the token, null if missing
     */
    Account findOrCreate(String firebaseUid, String name, String picture) {
        return find(firebaseUid).orElseGet(() -> {
            jdbc.sql("""
                            INSERT INTO users (firebase_uid, display_name, avatar_url)
                            VALUES (:uid, :name, :avatar) ON CONFLICT (firebase_uid) DO NOTHING
                            """)
                    .param("uid", firebaseUid)
                    .param("name", displayName(name))
                    .param("avatar", picture)
                    .update();
            return find(firebaseUid).orElseThrow();
        });
    }

    /**
     * Copies the profile of the token to the user. Writes, and so waits for a lock, only if something changed.
     *
     * @param name claim of the token, null if missing
     * @param picture claim of the token, null if missing
     */
    Account update(CurrentUser user, String name, String picture) {
        var updated = new Account(user.id(), displayName(name), picture);
        if (!updated.equals(new Account(user.id(), user.displayName(), user.avatarUrl()))) {
            jdbc.sql("UPDATE users SET display_name = :name, avatar_url = :avatar WHERE id = :id")
                    .param("name", updated.displayName())
                    .param("avatar", updated.avatarUrl())
                    .param("id", updated.id())
                    .update();
        }
        return updated;
    }

    private Optional<Account> find(String firebaseUid) {
        return jdbc.sql("SELECT id, display_name, avatar_url FROM users WHERE firebase_uid = :uid")
                .param("uid", firebaseUid)
                .query(Account.class)
                .optional();
    }

    private static String displayName(String name) {
        if (name == null || name.isBlank()) {
            return DEFAULT_NAME;
        }
        // Counted like PostgreSQL does, so an emoji is one character and is never cut in half
        return name.codePointCount(0, name.length()) <= MAX_NAME_LENGTH
                ? name
                : name.substring(0, name.offsetByCodePoints(0, MAX_NAME_LENGTH));
    }

    record Account(UUID id, String displayName, String avatarUrl) {}
}
