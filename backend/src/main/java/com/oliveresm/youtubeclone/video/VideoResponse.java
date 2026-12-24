package com.oliveresm.youtubeclone.video;

import java.time.Instant;
import java.util.UUID;

/** Video object of docs/api-contract.md section 3. */
public record VideoResponse(
        UUID id,
        String title,
        String description,
        Integer durationSeconds,
        long viewCount,
        Instant createdAt,
        Owner owner,
        String playbackUrl,
        String thumbnailUrl,
        VideoStatus status,
        FailureReason failureReason,
        ModerationStatus moderationStatus,
        Instant uploadRetryUntil) {

    public record Owner(UUID id, String displayName, String avatarUrl) {}
}
