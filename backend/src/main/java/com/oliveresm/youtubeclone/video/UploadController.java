package com.oliveresm.youtubeclone.video;

import com.oliveresm.youtubeclone.user.CurrentUser;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** docs/api-contract.md section 4. */
@RestController
class UploadController {

    private final UploadService uploads;

    UploadController(UploadService uploads) {
        this.uploads = uploads;
    }

    @PostMapping("/videos")
    @ResponseStatus(HttpStatus.CREATED)
    UploadService.CreatedUpload create(
            @RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @RequestBody CreateVideoRequest request) {
        return uploads.create(user, request);
    }

    @PostMapping("/videos/{id}/upload-permission")
    UploadPermission renew(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @PathVariable UUID id) {
        return uploads.renew(user, id);
    }
}
