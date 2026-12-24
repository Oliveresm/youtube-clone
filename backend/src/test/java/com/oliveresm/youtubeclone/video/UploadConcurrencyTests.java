package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.oliveresm.youtubeclone.config.ApiError;
import com.oliveresm.youtubeclone.config.ApiException;
import com.oliveresm.youtubeclone.video.UploadReservation.NewVideo;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

class UploadConcurrencyTests extends UploadTestBase {

    private static final String UID = "uid";
    /** Default size of the connection pool: no more requests can wait for a lock at once. */
    private static final int POOL_SIZE = 10;

    @Autowired
    private UploadReservation reservation;

    private final ExecutorService threads = Executors.newCachedThreadPool();

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    /** With 2 slots used the requests also compete for the last one, and the answer must not change. */
    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void twentyRequestsOfOneAccountStartOneUpload(int slotsUsed) throws Exception {
        insertUser(UID, slotsUsed);
        String token = token(UID);

        List<Future<HttpResponse<String>>> requests;
        try (Blocker blocker = new Blocker("SELECT 1 FROM users FOR UPDATE")) {
            requests = start(20, i -> () -> create(token));
            // They have passed the first checks and wait to reserve
            blocker.waitForBlocked(POOL_SIZE);
        }

        assertThat(codes(requests)).containsOnlyOnce("201").hasSize(20)
                .filteredOn("UPLOAD_IN_PROGRESS"::equals).hasSize(19);
        assertThat(slotsUsed(UID)).isEqualTo(slotsUsed + 1);
        assertThat(count("videos")).isEqualTo(1);
        assertUsage(RESERVED);
    }

    @Test
    void fortyAccountsStopAtTheDailyBrake() throws Exception {
        assertAccepted(8);
        assertUsage(7200);
    }

    @Test
    void fortyAccountsStopAtTheMonthlyBrake() throws Exception {
        // Room for 5 more, and the day is empty
        addUsage("MONTH", MONTH, 36000 - 5 * RESERVED);

        assertAccepted(5);
        assertThat(used("DAY", DAY)).isEqualTo(5 * RESERVED);
        assertThat(used("MONTH", MONTH)).isEqualTo(36000);
    }

    private void assertAccepted(int accepted) throws Exception {
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            tokens.add(token("uid-" + i));
        }

        List<String> codes = codes(start(40, i -> () -> create(tokens.get(i))));

        assertThat(codes).filteredOn("201"::equals).hasSize(accepted);
        assertThat(codes).filteredOn("DEMO_LIMIT_REACHED"::equals).hasSize(40 - accepted);
        assertThat(count("videos")).isEqualTo(accepted);
        assertThat(jdbc.sql("SELECT sum(upload_slots_used) FROM users").query(Integer.class).single())
                .isEqualTo(accepted);
    }

    @Test
    void simultaneousFirstRequestsCreateOneUser() throws Exception {
        String token = token(UID);

        List<Future<HttpResponse<String>>> requests;
        // An unfinished insert of the same user makes all of them wait at the same point
        try (Blocker blocker = new Blocker("INSERT INTO users (firebase_uid, display_name) VALUES ('uid', 'x')")) {
            requests = start(20, i -> () -> create(token));
            blocker.waitForBlocked(POOL_SIZE);
        }

        assertThat(codes(requests)).containsOnlyOnce("201")
                .filteredOn("UPLOAD_IN_PROGRESS"::equals).hasSize(19);
        assertThat(count("users")).isEqualTo(1);
    }

    // Reservation and settlement of the same user

    @Test
    void requestDuringAnOpenSettlementAnswersWithoutWaiting() throws Exception {
        UUID previous = insertReservedVideo(insertUser(UID, 1));

        Future<Boolean> settlement;
        try (Blocker blocker = new Blocker("SELECT 1 FROM users FOR UPDATE")) {
            settlement = threads.submit(() -> states.uploadExpired(previous));
            blocker.waitForBlocked(1);

            Future<HttpResponse<String>> request = threads.submit(() -> create(token(UID)));
            assertProblem(request.get(10, TimeUnit.SECONDS), 409, "UPLOAD_IN_PROGRESS");
            assertThat(settlement.isDone()).isFalse();
        }

        assertThat(settlement.get(10, TimeUnit.SECONDS)).isTrue();
        assertThat(slotsUsed(UID)).isZero();
        assertUsage(0);
    }

    /**
     * The reservation passed its first check before the previous upload existed. It gets the user while the
     * settlement of that upload is open and also needs the user: without the second check, a deadlock.
     */
    @Test
    void reservationThatMeetsAnOpenSettlementDoesNotDeadlock() throws Exception {
        UUID user = insertUser(UID, 1);
        UUID previous = insertReservedVideo(user);

        Future<?> newUpload;
        Future<Boolean> settlement;
        try (Blocker blocker = new Blocker("SELECT 1 FROM users FOR UPDATE")) {
            newUpload = threads.submit(() -> reservation.reserve(newVideo(user)));
            blocker.waitForBlocked(1);
            settlement = threads.submit(() -> states.uploadExpired(previous));
            blocker.waitForBlocked(2);
        }

        // First, because PostgreSQL would choose it as the victim of the deadlock
        assertThat(settlement.get(10, TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(() -> newUpload.get(10, TimeUnit.SECONDS))
                .cause()
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.error()).isEqualTo(ApiError.UPLOAD_IN_PROGRESS));
        assertThat(slotsUsed(UID)).isZero();
        assertThat(count("videos")).isEqualTo(1);
        assertUsage(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void reservationAndSettlementOfAProcessingVideoBothFinish(boolean reservationFirst) throws Exception {
        UUID user = insertUser(UID, 1);
        UUID previous = insertReservedVideo(user);
        states.processingStarted(previous);
        Callable<Object> reserve = () -> {
            reservation.reserve(newVideo(user));
            return true;
        };
        Callable<Object> settle = () -> states.transcodeComplete(previous, 612);

        Future<Object> first;
        Future<Object> second;
        // Both already hold what comes before the counters
        try (Blocker blocker = new Blocker("SELECT 1 FROM processing_usage FOR UPDATE")) {
            first = threads.submit(reservationFirst ? reserve : settle);
            blocker.waitForBlocked(1);
            second = threads.submit(reservationFirst ? settle : reserve);
            blocker.waitForBlocked(2);
        }

        assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(true);
        assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(true);
        assertThat(slotsUsed(UID)).isEqualTo(2);
        assertUsage(612 + RESERVED);
    }

    // Helpers

    private static NewVideo newVideo(UUID user) {
        return new NewVideo(UUID.randomUUID(), user, "New", "", NOW);
    }

    private interface Task {
        Callable<HttpResponse<String>> number(int i);
    }

    private List<Future<HttpResponse<String>>> start(int count, Task task) {
        CountDownLatch ready = new CountDownLatch(count);
        List<Future<HttpResponse<String>>> results = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Callable<HttpResponse<String>> request = task.number(i);
            results.add(threads.submit(() -> {
                ready.countDown();
                ready.await();
                return request.call();
            }));
        }
        return results;
    }

    /** "201" for an accepted upload, the code of the error for the rest. */
    private List<String> codes(List<Future<HttpResponse<String>>> requests) throws Exception {
        List<String> codes = new ArrayList<>();
        for (Future<HttpResponse<String>> request : requests) {
            HttpResponse<String> response = request.get(60, TimeUnit.SECONDS);
            codes.add(response.statusCode() == 201 ? "201" : read(response).path("code").asString(response.body()));
        }
        return codes;
    }

    /** Holds the locks of a statement until it is closed. Its connection is not one of the pool. */
    private static class Blocker implements AutoCloseable {

        private final Connection connection;
        private final Statement statement;

        Blocker(String sql) throws SQLException {
            connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            connection.setAutoCommit(false);
            statement = connection.createStatement();
            statement.execute(sql);
        }

        void waitForBlocked(int count) throws Exception {
            Instant limit = Instant.now().plus(Duration.ofSeconds(20));
            while (blocked() < count) {
                assertThat(Instant.now()).as("%s threads should be waiting", count).isBefore(limit);
                Thread.sleep(20);
            }
        }

        private int blocked() throws SQLException {
            // The statistics are frozen inside a transaction
            statement.execute("SELECT pg_stat_clear_snapshot()");
            try (ResultSet result = statement.executeQuery("""
                    SELECT count(*) FROM pg_stat_activity
                     WHERE datname = current_database() AND wait_event_type = 'Lock'
                    """)) {
                result.next();
                return result.getInt(1);
            }
        }

        @Override
        public void close() throws SQLException {
            connection.rollback();
            connection.close();
        }
    }
}
