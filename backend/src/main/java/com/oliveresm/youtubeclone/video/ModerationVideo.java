package com.oliveresm.youtubeclone.video;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

/**
 * Video of the moderation queue. Only the admin can know whether the owner is blocked, so the field is not part of
 * {@link VideoResponse}.
 */
public record ModerationVideo(@JsonUnwrapped VideoResponse video, boolean ownerCanUpload) {}
