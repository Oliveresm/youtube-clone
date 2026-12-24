package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.user.CurrentUser;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** docs/api-contract.md sections 2, 3 and 5. In the public endpoints the user is null for a visitor. */
@RestController
class VideoController {

    private static final String DEFAULT_LIMIT = "20";

    private final VideoQueries videos;
    private final VideoService service;
    private final VideoViews views;

    VideoController(VideoQueries videos, VideoService service, VideoViews views) {
        this.videos = videos;
        this.service = service;
        this.views = views;
    }

    @GetMapping("/videos")
    VideoPage<VideoResponse> list(
            @RequestParam(defaultValue = DEFAULT_LIMIT) int limit, @RequestParam(required = false) String cursor) {
        return videos.publicVideos(limit, cursor);
    }

    @GetMapping("/me/videos")
    VideoPage<VideoResponse> listOwn(
            @RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user,
            @RequestParam(defaultValue = DEFAULT_LIMIT) int limit,
            @RequestParam(required = false) String cursor) {
        return videos.ownedBy(user.id(), limit, cursor);
    }

    @GetMapping("/videos/{id}")
    VideoResponse get(
            @RequestAttribute(name = CurrentUser.ATTRIBUTE, required = false) CurrentUser user,
            @PathVariable UUID id) {
        return videos.visible(id, user);
    }

    @PatchMapping("/videos/{id}")
    VideoResponse update(
            @RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user,
            @PathVariable UUID id,
            @RequestBody UpdateVideoRequest request) {
        return service.update(user, id, request);
    }

    @DeleteMapping("/videos/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable UUID id) {
        service.delete(user, id);
    }

    @PostMapping("/videos/{id}/views")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void view(
            @RequestAttribute(name = CurrentUser.ATTRIBUTE, required = false) CurrentUser user,
            @PathVariable UUID id) {
        views.register(id, user);
    }
}
