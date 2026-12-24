package com.oliveresm.youtubeclone.user;

import com.oliveresm.youtubeclone.config.UploadProperties;
import com.oliveresm.youtubeclone.config.UploadProperties.VideoLimits;
import com.oliveresm.youtubeclone.usage.AppSettings;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

/** docs/api-contract.md section 5. */
@RestController
class MeController {

    private final UserAccounts accounts;
    private final UploadSlots uploadSlots;
    private final AppSettings settings;
    private final UploadProperties properties;

    MeController(
            UserAccounts accounts, UploadSlots uploadSlots, AppSettings settings, UploadProperties properties) {
        this.accounts = accounts;
        this.uploadSlots = uploadSlots;
        this.settings = settings;
        this.properties = properties;
    }

    @GetMapping("/me")
    Me me(@RequestAttribute(CurrentUser.ATTRIBUTE) CurrentUser user, @AuthenticationPrincipal Jwt token) {
        UserAccounts.Account account =
                accounts.update(user, token.getClaimAsString("name"), token.getClaimAsString("picture"));
        UploadSlots.Usage usage = uploadSlots.usage(user.id());
        VideoLimits limits = user.admin() ? properties.admin() : properties.user();
        return new Me(
                account.id(),
                account.displayName(),
                account.avatarUrl(),
                user.admin(),
                new Uploads(
                        user.admin() || (usage.canUpload() && settings.uploadsEnabled()),
                        usage.slotsUsed(),
                        user.admin() ? null : properties.slotsPerAccount(),
                        limits.maxDuration().toSeconds(),
                        limits.maxFileSize().toBytes()));
    }

    /** @param isAdmin only decides what the interface shows */
    record Me(UUID id, String displayName, String avatarUrl, boolean isAdmin, Uploads uploads) {}

    /** @param slotsMax null for the admin, who has no limit */
    record Uploads(boolean allowed, int slotsUsed, Integer slotsMax, long maxDurationSeconds, long maxFileBytes) {}
}
