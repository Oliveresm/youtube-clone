package com.oliveresm.youtubeclone.messaging;

/** The message does not follow docs/worker-contract.md section 6. Trying again would not help. */
class MalformedMessageException extends RuntimeException {

    MalformedMessageException(String message) {
        super(message);
    }
}
