package com.oliveresm.youtubeclone.usage;

import java.time.LocalDate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Daily and monthly counters of the global brake (docs/limits-and-abuse.md). */
@Component
public class ProcessingUsage {

    private final JdbcClient jdbc;

    ProcessingUsage(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Reserves time in the counters of a day and its month. Locks the day and then the month, so the caller must
     * already hold the user.
     *
     * @return false if a limit is reached. The day may already be counted, so the caller must roll back
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reserve(LocalDate day, long seconds, long dayLimit, long monthLimit) {
        LocalDate month = day.withDayOfMonth(1);
        jdbc.sql("""
                        INSERT INTO processing_usage (period_type, period_start)
                        VALUES ('DAY', :day), ('MONTH', :month) ON CONFLICT DO NOTHING
                        """)
                .param("day", day)
                .param("month", month)
                .update();
        return add("DAY", day, seconds, dayLimit) && add("MONTH", month, seconds, monthLimit);
    }

    private boolean add(String periodType, LocalDate periodStart, long seconds, long limit) {
        return jdbc.sql("""
                        UPDATE processing_usage SET used_seconds = used_seconds + :seconds
                         WHERE period_type = :type AND period_start = :start AND used_seconds + :seconds <= :limit
                        """)
                .param("seconds", seconds)
                .param("type", periodType)
                .param("start", periodStart)
                .param("limit", limit)
                .update() == 1;
    }

    /**
     * Returns reserved time to the counters of the day it was reserved. Locks the day and then the month, so the
     * caller must already hold the video and the user, if it needs them.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void giveBack(LocalDate reservedOn, int seconds) {
        if (seconds == 0) {
            // Nothing to return. Admin videos end here: their counters may not exist
            return;
        }
        subtract("DAY", reservedOn, seconds);
        subtract("MONTH", reservedOn.withDayOfMonth(1), seconds);
    }

    private void subtract(String periodType, LocalDate periodStart, int seconds) {
        int rows = jdbc.sql("""
                        UPDATE processing_usage SET used_seconds = used_seconds - :seconds
                         WHERE period_type = :type AND period_start = :start
                        """)
                .param("seconds", seconds)
                .param("type", periodType)
                .param("start", periodStart)
                .update();
        if (rows == 0) {
            // The reservation created it, so the data is damaged: fail and roll back
            throw new IllegalStateException("Missing usage counter " + periodType + " " + periodStart);
        }
    }
}
