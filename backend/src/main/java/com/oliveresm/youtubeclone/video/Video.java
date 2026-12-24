package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.user.User;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * docs/data-model.md section 3. The state and the settlement change only through {@link VideoStateService}.
 * Accessors are added by the tasks that need them.
 */
@Entity
@Table(name = "videos")
public class Video {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id")
    private User owner;

    private String title;
    private String description;

    @Enumerated(EnumType.STRING)
    private VideoStatus status;

    @Enumerated(EnumType.STRING)
    private FailureReason failureReason;

    @Enumerated(EnumType.STRING)
    private ModerationStatus moderationStatus;

    private Integer durationSeconds;
    private long viewCount;
    private int reservedSeconds;
    private LocalDate reservedOn;
    private Integer chargedSeconds;
    private Instant createdAt;
    private Instant processingStartedAt;
    private Instant readyAt;
    private Instant deletedAt;

    protected Video() {}
}
