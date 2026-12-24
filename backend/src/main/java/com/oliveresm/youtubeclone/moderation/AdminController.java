package com.oliveresm.youtubeclone.moderation;

import com.oliveresm.youtubeclone.config.ApiError;
import com.oliveresm.youtubeclone.config.ApiException;
import com.oliveresm.youtubeclone.usage.AppSettings;
import com.oliveresm.youtubeclone.user.CurrentUser;
import com.oliveresm.youtubeclone.user.UploadSlots;
import com.oliveresm.youtubeclone.video.ModerationStatus;
import com.oliveresm.youtubeclone.video.ModerationVideo;
import com.oliveresm.youtubeclone.video.VideoPage;
import com.oliveresm.youtubeclone.video.VideoQueries;
import com.oliveresm.youtubeclone.video.VideoResponse;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** docs/api-contract.md section 6. SecurityConfig lets only the admin reach any path under /admin. */
@RestController
@RequestMapping("/admin")
class AdminController {

    private final VideoQueries videos;
    private final VideoModeration moderation;
    private final UploadSlots uploadSlots;
    private final AppSettings settings;

    AdminController(
            VideoQueries videos, VideoModeration moderation, UploadSlots uploadSlots, AppSettings settings) {
        this.videos = videos;
        this.moderation = moderation;
        this.uploadSlots = uploadSlots;
        this.settings = settings;
    }

    @GetMapping("/videos")
    VideoPage<ModerationVideo> list(
            @RequestParam(name = "moderation", defaultValue = "PENDING") ModerationStatus status,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(required = false) String cursor) {
        return videos.moderationQueue(status, limit, cursor);
    }

    @PutMapping("/videos/{id}/moderation")
    VideoResponse moderate(
            @RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser admin,
            @PathVariable UUID id,
            @RequestBody ModerationRequest request) {
        return moderation.decide(admin, id, request.decision());
    }

    @PutMapping("/users/{id}/can-upload")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setCanUpload(@PathVariable UUID id, @RequestBody CanUploadRequest request) {
        if (!uploadSlots.setCanUpload(id, required("canUpload", request.canUpload()))) {
            throw new ApiException(ApiError.NOT_FOUND);
        }
    }

    @GetMapping("/settings")
    Settings settings() {
        return new Settings(settings.uploadsEnabled());
    }

    @PutMapping("/settings")
    Settings updateSettings(@RequestBody Settings request) {
        settings.setUploadsEnabled(required("uploadsEnabled", request.uploadsEnabled()));
        return request;
    }

    private static boolean required(String field, Boolean value) {
        if (value == null) {
            throw ApiException.validationFailed(Map.of(field, "must not be null"));
        }
        return value;
    }

    /** @param status text, because Jackson would also read a number as a constant of the enum */
    record ModerationRequest(String status) {

        ModerationStatus decision() {
            if ("APPROVED".equals(status)) {
                return ModerationStatus.APPROVED;
            }
            if ("REJECTED".equals(status)) {
                return ModerationStatus.REJECTED;
            }
            throw ApiException.validationFailed(Map.of("status", "must be APPROVED or REJECTED"));
        }
    }

    record CanUploadRequest(Boolean canUpload) {}

    record Settings(Boolean uploadsEnabled) {}
}
