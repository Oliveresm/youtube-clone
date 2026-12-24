package com.oliveresm.youtubeclone.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;

/** The loop against a simulated SQS, to control every answer and measure the pauses. */
class StatusConsumerLoopTests {

    private static final Duration MIN = Duration.ofMillis(200);
    private static final Duration MAX = Duration.ofMillis(800);

    private final SqsClient sqs = mock(SqsClient.class);
    private final StatusMessageHandler handler = mock(StatusMessageHandler.class);
    private final JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
    private final List<ReceiveMessageRequest> receives = new CopyOnWriteArrayList<>();
    /** Times of the calls to receive, in ms. */
    private final List<Long> times = new CopyOnWriteArrayList<>();
    private final StatusConsumer consumer = new StatusConsumer(
            () -> sqs,
            handler,
            jdbc,
            new StatusQueueProperties("http://localhost:9324/000000000000/status", MIN, MAX));

    @AfterEach
    void stop() {
        consumer.stop();
    }

    @Test
    void waitsLongerAfterEveryFailureAndStartsOverAfterASuccess() {
        // The 6th call works
        answer(call -> {
            if (call == 6) {
                return empty();
            }
            throw SdkClientException.create("SQS is down");
        });
        consumer.start();
        waitForReceives(8);

        assertPause(1, 200);
        assertPause(2, 400);
        assertPause(3, 800);
        assertPause(4, 800);
        assertPause(5, 800);
        // The 7th follows the success at once, and its failure starts from the minimum
        assertThat(times.get(7) - times.get(6)).isBetween(190L, 700L);
    }

    @Test
    void aFailedDeletionAlsoPauses() {
        answer(call -> message("body"));
        when(sqs.deleteMessage(any(Consumer.class))).thenThrow(SdkClientException.create("SQS is down"));
        consumer.start();
        waitForReceives(3);

        assertPause(1, 200);
        assertPause(2, 400);
    }

    @Test
    void asksForOneMessageWithTheLongestPoll() {
        answer(call -> pausedEmpty());
        consumer.start();
        waitForReceives(1);

        assertThat(receives.get(0).waitTimeSeconds()).isEqualTo(20);
        assertThat(receives.get(0).maxNumberOfMessages()).isEqualTo(1);
    }

    @Test
    void noErrorKillsTheConsumer() {
        answer(call -> switch (call) {
            case 1 -> throw new NoClassDefFoundError("receive");
            case 2 -> message("bad");
            case 3 -> message("good");
            default -> pausedEmpty();
        });
        doThrow(new StackOverflowError("handler")).when(handler).handle("bad");
        consumer.start();

        verify(handler, timeout(10_000)).handle("good");
        waitForReceives(4);
        assertThat(consumer.isRunning()).isTrue();
        // Only the good one
        verify(sqs).deleteMessage(any(Consumer.class));
    }

    @Test
    void doesNotCallSqsWhileTheDatabaseIsDown() {
        answer(call -> pausedEmpty());
        when(jdbc.sql(anyString())).thenThrow(new DataAccessResourceFailureException("down"));
        consumer.start();

        verify(jdbc, timeout(10_000).atLeast(3)).sql("SELECT 1");
        assertThat(receives).isEmpty();

        doReturn(mock(JdbcClient.StatementSpec.class, RETURNS_DEEP_STUBS))
                .when(jdbc)
                .sql(anyString());
        waitForReceives(1);
    }

    @Test
    void stopsDuringAPauseAndCanStartAgain() {
        answer(call -> {
            throw SdkClientException.create("SQS is down");
        });
        consumer.start();
        waitForReceives(3);
        long start = System.nanoTime();
        consumer.stop();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(700));
        assertThat(consumer.isRunning()).isFalse();

        int calls = receives.size();
        verify(handler, after(1000).never()).handle(any());
        assertThat(receives).hasSize(calls);

        consumer.start();
        waitForReceives(calls + 1);
        verify(sqs, never()).deleteMessage(any(Consumer.class));
    }

    private void answer(IntFunction<ReceiveMessageResponse> answers) {
        when(sqs.receiveMessage(any(Consumer.class))).thenAnswer(invocation -> {
            ReceiveMessageRequest.Builder request = ReceiveMessageRequest.builder();
            invocation.<Consumer<ReceiveMessageRequest.Builder>>getArgument(0).accept(request);
            times.add(System.nanoTime() / 1_000_000);
            receives.add(request.build());
            return answers.apply(receives.size());
        });
    }

    private void waitForReceives(int count) {
        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> receives.size() >= count);
    }

    /** After the given call, counted from 1. The upper bound is wide, for slow machines. */
    private void assertPause(int call, long expected) {
        assertThat(times.get(call) - times.get(call - 1)).isBetween(expected - 10, expected + 600);
    }

    private static ReceiveMessageResponse message(String body) {
        return ReceiveMessageResponse.builder()
                .messages(Message.builder().messageId("id").receiptHandle("handle").body(body).build())
                .build();
    }

    private static ReceiveMessageResponse empty() {
        return ReceiveMessageResponse.builder().build();
    }

    /** Like a short long poll, so the loop does not spin. */
    private static ReceiveMessageResponse pausedEmpty() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return empty();
    }
}
