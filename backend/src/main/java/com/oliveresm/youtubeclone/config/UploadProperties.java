package com.oliveresm.youtubeclone.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * Upload limits (docs/limits-and-abuse.md sections 1 to 3).
 *
 * @param user limits per video. Every upload reserves its {@code maxDuration}
 * @param admin technical ceilings per video of the admin, who has no other limit
 * @param dailyLimit global brake on processed time per UTC day
 * @param monthlyLimit global brake on processed time per UTC month
 * @param permissionExpiry how long S3 accepts a signed permission
 * @param retryWindow how long the owner can ask for a new permission, from the creation of the video
 * @param deadline when the file must be in S3, from the creation of the video
 */
@ConfigurationProperties("app.uploads")
public record UploadProperties(
        int slotsPerAccount,
        VideoLimits user,
        VideoLimits admin,
        Duration dailyLimit,
        Duration monthlyLimit,
        Duration permissionExpiry,
        Duration retryWindow,
        Duration deadline) {

    public UploadProperties {
        if (slotsPerAccount < 1) {
            throw new IllegalArgumentException("app.uploads.slots-per-account must be positive");
        }
        requireLimits(user, "user");
        requireLimits(admin, "admin");
        requirePositive(dailyLimit, "daily-limit");
        requirePositive(monthlyLimit, "monthly-limit");
        requirePositive(permissionExpiry, "permission-expiry");
        requirePositive(retryWindow, "retry-window");
        requirePositive(deadline, "deadline");
    }

    public record VideoLimits(Duration maxDuration, DataSize maxFileSize) {}

    private static void requireLimits(VideoLimits limits, String name) {
        if (limits == null || limits.maxFileSize() == null || limits.maxFileSize().toBytes() < 1) {
            throw new IllegalArgumentException("app.uploads." + name + ".max-file-size must be positive");
        }
        requirePositive(limits.maxDuration(), name + ".max-duration");
    }

    private static void requirePositive(Duration value, String name) {
        // Limits are used in whole seconds
        if (value == null || value.toSeconds() < 1) {
            throw new IllegalArgumentException("app.uploads." + name + " must be at least 1 s");
        }
    }
}
