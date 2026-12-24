package com.oliveresm.youtubeclone.video;

import java.util.UUID;

/** Converted files of the videos, in the processed bucket. */
public interface VideoFiles {

    /**
     * Deletes every converted file of a video. It is not an error if there are none. It can take several network
     * calls, so it must run outside a transaction.
     *
     * @throws RuntimeException if some file may still exist
     */
    void deleteAll(UUID videoId);
}
