package com.oliveresm.youtubeclone.messaging;

import com.oliveresm.youtubeclone.video.FailureReason;
import com.oliveresm.youtubeclone.video.VideoService;
import com.oliveresm.youtubeclone.video.VideoStateService;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Applies one message of the {@code status} queue (docs/worker-contract.md section 6). */
@Component
public class StatusMessageHandler {

    private static final Logger log = LoggerFactory.getLogger(StatusMessageHandler.class);

    private final JsonMapper json;
    private final VideoStateService states;
    private final VideoService videos;

    StatusMessageHandler(JsonMapper json, VideoStateService states, VideoService videos) {
        this.json = json;
        this.states = states;
        this.videos = videos;
    }

    /**
     * Returns normally if the message is finished, even if it changed nothing. Must run outside a transaction,
     * because it can wait for S3.
     *
     * @throws MalformedMessageException if the message can never be processed
     * @throws RuntimeException if it may work later
     */
    void handle(String body) {
        JsonNode message = parse(body);
        String type = text(message, "type");
        switch (type) {
            case "PROCESSING_STARTED" -> {
                UUID id = videoId(message);
                report(type, id, states.processingStarted(id));
            }
            case "TRANSCODE_COMPLETE" -> {
                UUID id = videoId(message);
                report(type, id, states.transcodeComplete(id, durationSeconds(message)));
                // Even if nothing changed: an earlier attempt may have failed exactly here
                videos.deleteFilesIfHidden(id);
            }
            case "TRANSCODE_ERROR" -> {
                UUID id = videoId(message);
                report(type, id, states.transcodeError(id, reason(message)));
            }
            default -> throw new MalformedMessageException("unknown type");
        }
    }

    private static void report(String type, UUID id, boolean changed) {
        if (changed) {
            log.info("{} applied to video {}", type, id);
        } else {
            log.info("{} ignored: repeated, out of order or unknown video {}", type, id);
        }
    }

    private JsonNode parse(String body) {
        JsonNode message;
        try {
            message = json.readTree(body);
        } catch (JacksonException e) {
            throw new MalformedMessageException("not valid JSON");
        }
        if (!message.isObject()) {
            throw new MalformedMessageException("not a JSON object");
        }
        return message;
    }

    private static String text(JsonNode message, String field) {
        JsonNode value = message.get(field);
        if (value == null || !value.isString()) {
            throw new MalformedMessageException(field + " is missing or is not text");
        }
        return value.asString();
    }

    private static UUID videoId(JsonNode message) {
        String text = text(message, "videoId");
        try {
            UUID id = UUID.fromString(text);
            // fromString also accepts shortened forms
            if (id.toString().equalsIgnoreCase(text)) {
                return id;
            }
        } catch (IllegalArgumentException e) {
            // Same answer as below
        }
        throw new MalformedMessageException("videoId is not a UUID");
    }

    private static int durationSeconds(JsonNode message) {
        JsonNode value = message.get("durationSeconds");
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 1) {
            throw new MalformedMessageException("durationSeconds is not a positive integer");
        }
        return value.asInt();
    }

    private static FailureReason reason(JsonNode message) {
        return switch (text(message, "reason")) {
            case "TOO_LONG" -> FailureReason.TOO_LONG;
            case "INVALID_VIDEO" -> FailureReason.INVALID_VIDEO;
            case "TRANSCODE_FAILED" -> FailureReason.TRANSCODE_FAILED;
            // The other reasons belong to the cleanup job
            default -> throw new MalformedMessageException("reason is not one of the worker");
        };
    }
}
