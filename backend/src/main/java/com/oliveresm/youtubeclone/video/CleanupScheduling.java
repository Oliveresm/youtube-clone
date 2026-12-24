package com.oliveresm.youtubeclone.video;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Makes {@link CleanupJob} run on its own. Only the tests turn it off. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.cleanup.enabled", matchIfMissing = true)
class CleanupScheduling {}
