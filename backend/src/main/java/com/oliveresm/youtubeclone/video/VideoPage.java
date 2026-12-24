package com.oliveresm.youtubeclone.video;

import java.util.List;

/** @param nextCursor null if there are no more pages */
public record VideoPage<T>(List<T> items, String nextCursor) {}
