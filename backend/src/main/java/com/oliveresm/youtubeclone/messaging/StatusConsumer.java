package com.oliveresm.youtubeclone.messaging;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.simple.JdbcClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;

/**
 * Reads the {@code status} queue in its own thread, one message at a time, so a slow message never uses up the
 * visibility timeout of others. A message is deleted only after it was processed. Otherwise SQS delivers it again,
 * and moves it to the DLQ after the maximum number of attempts.
 *
 * <p>Several consumers can run at once: the state changes are conditional.
 */
public class StatusConsumer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(StatusConsumer.class);

    private static final int LONG_POLL_SECONDS = 20;
    /** ECS kills the task 30 s after asking it to stop. */
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(25);

    private final Supplier<SqsClient> clients;
    private final StatusMessageHandler handler;
    private final JdbcClient jdbc;
    private final StatusQueueProperties properties;

    private Loop loop;

    /** @param clients creates the client of each start, because stopping closes it */
    public StatusConsumer(
            Supplier<SqsClient> clients, StatusMessageHandler handler, JdbcClient jdbc, StatusQueueProperties properties) {
        this.clients = clients;
        this.handler = handler;
        this.jdbc = jdbc;
        this.properties = properties;
    }

    @Override
    public synchronized void start() {
        if (loop == null) {
            loop = new Loop(clients.get());
            loop.thread.start();
        }
    }

    /** Finishes the message in progress. Without one, it does not wait for the long poll to end. */
    @Override
    public synchronized void stop() {
        if (loop != null) {
            loop.stop();
            loop = null;
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return loop != null && loop.thread.isAlive();
    }

    private final class Loop implements Runnable {

        private final SqsClient sqs;
        private final Thread thread = new Thread(this, "status-consumer");
        private final CountDownLatch stopping = new CountDownLatch(1);
        /** No message is being processed, so the thread can be cut off. Guarded by this. */
        private boolean waiting;

        Loop(SqsClient sqs) {
            this.sqs = sqs;
            thread.setDaemon(true);
        }

        @Override
        public void run() {
            Duration pause = properties.minPause();
            try {
                while (!isStopping()) {
                    try {
                        next();
                        pause = properties.minPause();
                    } catch (Throwable e) {
                        // Whatever it is, the consumer must go on
                        if (!isStopping()) {
                            logFailure(pause, e);
                            pause(pause);
                            pause = longer(pause);
                        }
                    }
                }
            } finally {
                sqs.close();
            }
        }

        /** Fails if the database or SQS do, but not if the message does. */
        private void next() {
            for (Message message : receive()) {
                if (process(message)) {
                    sqs.deleteMessage(request ->
                            request.queueUrl(properties.url()).receiptHandle(message.receiptHandle()));
                }
            }
        }

        private List<Message> receive() {
            synchronized (this) {
                if (isStopping()) {
                    return List.of();
                }
                waiting = true;
            }
            try {
                // While the database is down, receiving would only use up the attempts of good messages
                jdbc.sql("SELECT 1").query(Integer.class).single();
                return sqs.receiveMessage(request -> request.queueUrl(properties.url())
                                .maxNumberOfMessages(1)
                                .waitTimeSeconds(LONG_POLL_SECONDS))
                        .messages();
            } finally {
                synchronized (this) {
                    waiting = false;
                    // A late interruption must not reach the message
                    Thread.interrupted();
                }
            }
        }

        private boolean process(Message message) {
            try {
                handler.handle(message.body());
                return true;
            } catch (MalformedMessageException e) {
                log.error("Malformed status message {}, left for the DLQ: {}", message.messageId(), e.getMessage());
            } catch (Throwable e) {
                log.warn("Status message {} failed, SQS will deliver it again", message.messageId(), e);
            }
            return false;
        }

        private void logFailure(Duration pause, Throwable failure) {
            try {
                log.warn("Could not read the status queue, next attempt in {} ms", pause.toMillis(), failure);
            } catch (Throwable e) {
                // Not even a failure of the log stops the consumer
            }
        }

        private Duration longer(Duration pause) {
            Duration twice = pause.multipliedBy(2);
            return twice.compareTo(properties.maxPause()) > 0 ? properties.maxPause() : twice;
        }

        /** Ends early when stopping. */
        private void pause(Duration pause) {
            try {
                stopping.await(pause.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                // Only stop() interrupts, and the loop checks it
            }
        }

        private boolean isStopping() {
            return stopping.getCount() == 0;
        }

        void stop() {
            synchronized (this) {
                stopping.countDown();
                if (waiting) {
                    // Interrupts the wait for a database connection; closing the client ends the long poll
                    thread.interrupt();
                    sqs.close();
                }
            }
            try {
                thread.join(STOP_TIMEOUT.toMillis());
                if (thread.isAlive()) {
                    log.warn("The status message in progress did not finish in time, SQS will deliver it again");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
