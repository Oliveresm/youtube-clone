package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.config.ApiError;
import com.oliveresm.youtubeclone.config.ApiException;
import com.oliveresm.youtubeclone.config.UploadProperties;
import com.oliveresm.youtubeclone.config.UploadProperties.VideoLimits;
import com.oliveresm.youtubeclone.usage.AppSettings;
import com.oliveresm.youtubeclone.user.CurrentUser;
import com.oliveresm.youtubeclone.user.UploadSlots;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Upload permissions. The order of the checks is the one of docs/limits-and-abuse.md section 2. */
@Service
class UploadService {

    private final AppSettings settings;
    private final UploadSlots uploadSlots;
    private final UploadReservation reservation;
    private final PresignedPostSigner signer;
    private final UploadProperties properties;
    private final VideoQueries videos;
    private final Clock clock;

    UploadService(
            AppSettings settings,
            UploadSlots uploadSlots,
            UploadReservation reservation,
            PresignedPostSigner signer,
            UploadProperties properties,
            VideoQueries videos,
            Clock clock) {
        this.settings = settings;
        this.uploadSlots = uploadSlots;
        this.reservation = reservation;
        this.signer = signer;
        this.properties = properties;
        this.videos = videos;
        this.clock = clock;
    }

    CreatedUpload create(CurrentUser user, CreateVideoRequest request) {
        request.validate();
        requireUploadsAllowed(user);
        VideoLimits limits = limits(user);
        if (request.durationSeconds() > limits.maxDuration().toSeconds()) {
            throw new ApiException(ApiError.VIDEO_TOO_LONG);
        }
        if (request.sizeBytes() > limits.maxFileSize().toBytes()) {
            throw new ApiException(ApiError.FILE_TOO_LARGE);
        }
        // Before any lock, so a request that cannot succeed never waits for a settlement
        if (!user.admin() && reservation.hasUploadInProgress(user.id())) {
            throw new ApiException(ApiError.UPLOAD_IN_PROGRESS);
        }

        UUID id = UUID.randomUUID();
        Instant now = now();
        // Signed before reserving: if it fails nothing was reserved, and finding the credentials, which can need the
        // network, never happens with the global counters locked
        UploadPermission permission = sign(id, now, limits, now);
        var video = new UploadReservation.NewVideo(id, user.id(), request.title(), request.description(), now);
        if (user.admin()) {
            reservation.createForAdmin(video);
        } else {
            reservation.reserve(video);
        }
        return new CreatedUpload(response(video, user), permission);
    }

    /** New permission for the same video. It uses no slot and keeps the upload deadline. */
    UploadPermission renew(CurrentUser user, UUID videoId) {
        VideoResponse video = videos.visible(videoId, user);
        if (!video.owner().id().equals(user.id())) {
            throw new ApiException(ApiError.FORBIDDEN);
        }
        requireUploadsAllowed(user);
        Instant now = now();
        if (video.uploadRetryUntil() == null || !now.isBefore(video.uploadRetryUntil())) {
            throw new ApiException(ApiError.UPLOAD_WINDOW_CLOSED);
        }
        return sign(videoId, video.createdAt(), limits(user), now);
    }

    private void requireUploadsAllowed(CurrentUser user) {
        if (user.admin()) {
            return;
        }
        if (!settings.uploadsEnabled()) {
            throw new ApiException(ApiError.UPLOADS_DISABLED);
        }
        if (!uploadSlots.canUpload(user.id())) {
            throw new ApiException(ApiError.UPLOAD_NOT_ALLOWED);
        }
    }

    /** Key and metadata: docs/worker-contract.md section 2. */
    private UploadPermission sign(UUID videoId, Instant createdAt, VideoLimits limits, Instant now) {
        Map<String, String> metadata = Map.of(
                "x-amz-meta-upload-deadline",
                Long.toString(createdAt.plus(properties.deadline()).getEpochSecond()),
                "x-amz-meta-max-duration-seconds",
                Long.toString(limits.maxDuration().toSeconds()));
        return signer.sign("raw/" + videoId + ".mp4", limits.maxFileSize().toBytes(), metadata, now);
    }

    private VideoLimits limits(CurrentUser user) {
        return user.admin() ? properties.admin() : properties.user();
    }

    /** With the precision of PostgreSQL, which would round the creation time and could change the deadline. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private VideoResponse response(UploadReservation.NewVideo video, CurrentUser user) {
        return new VideoResponse(
                video.id(),
                video.title(),
                video.description(),
                null,
                0,
                video.createdAt(),
                new VideoResponse.Owner(user.id(), user.displayName(), user.avatarUrl()),
                null,
                null,
                VideoStatus.UPLOADING,
                null,
                user.admin() ? ModerationStatus.APPROVED : ModerationStatus.PENDING,
                video.createdAt().plus(properties.retryWindow()));
    }

    record CreatedUpload(VideoResponse video, UploadPermission upload) {}
}
