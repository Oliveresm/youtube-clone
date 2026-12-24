package com.oliveresm.youtubeclone.user;

import java.util.UUID;

/** The signed-in user of a request. Controllers receive it as the request attribute {@link #ATTRIBUTE}. */
public record CurrentUser(UUID id, String displayName, String avatarUrl, boolean admin) {

    public static final String ATTRIBUTE = "currentUser";
}
