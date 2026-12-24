package com.oliveresm.youtubeclone.user;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** docs/data-model.md section 3. Accessors are added by the tasks that need them. */
@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private String firebaseUid;
    private String displayName;
    private String avatarUrl;
    private boolean canUpload;
    private int uploadSlotsUsed;
    private Instant createdAt;

    protected User() {}
}
