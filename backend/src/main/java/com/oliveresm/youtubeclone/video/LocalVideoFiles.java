package com.oliveresm.youtubeclone.video;

import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** The local profile has no converted files and never contacts AWS. */
@Component
@Profile("local")
class LocalVideoFiles implements VideoFiles {

    @Override
    public void deleteAll(UUID videoId) {}
}
