package com.oliveresm.youtubeclone.video;

import java.util.List;

/** @param nextCursor null if there are no more pages */
record VideoPage(List<VideoResponse> items, String nextCursor) {}
