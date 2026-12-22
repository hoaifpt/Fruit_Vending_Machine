package com.fruitmachine.backend.customerreport.job;

import com.fruitmachine.backend.customerreport.config.PublicReportProperties;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issue #114, daily: bank details are deleted 30 days after the report was resolved or rejected, or after its order was refunded. The
 * report itself stays, with bank_purged_at.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReportBankPurgeJob {
    private final JdbcTemplate jdbc;
    private final PublicReportProperties properties;

    /** @return how many reports lost their bank details */
    @Transactional
    public int purge(Instant now) {
        Timestamp cutoff = Timestamp.from(now.minus(properties.bankRetention()));
        int purged = jdbc.update("""
                UPDATE customer_reports r
                SET bank_name = NULL, bank_account_number_enc = NULL, bank_account_last4 = NULL, bank_account_holder_enc = NULL, bank_purged_at = ?
                WHERE r.bank_name IS NOT NULL
                  AND ((r.status IN ('RESOLVED', 'REJECTED') AND r.resolved_at <= ?)
                       OR EXISTS (SELECT 1 FROM orders o WHERE o.id = r.order_id AND o.refunded_at <= ?))""",
                Timestamp.from(now.truncatedTo(ChronoUnit.MICROS)), cutoff, cutoff);
        if (purged > 0) log.info("Bank details of {} customer reports deleted after the retention", purged);
        return purged;
    }

    /** The schedule only; tests call {@link #purge} directly. */
    @Component
    @RequiredArgsConstructor
    @ConditionalOnProperty(name = "app.public-report.bank-purge.enabled", havingValue = "true", matchIfMissing = true)
    static class Tick {
        private final ReportBankPurgeJob job;
        private final Clock clock;

        @Scheduled(cron = "${app.public-report.bank-purge.cron:0 45 3 * * *}", zone = "${app.business-zone:Asia/Ho_Chi_Minh}")
        public void run() {
            try {
                job.purge(clock.instant());
            } catch (RuntimeException ex) {
                log.error("Bank details could not be purged: {}", ex.getClass().getSimpleName());
            }
        }
    }
}
