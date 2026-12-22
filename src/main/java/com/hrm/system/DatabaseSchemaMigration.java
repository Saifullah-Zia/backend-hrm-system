package com.hrm.system;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Idempotent schema fixes for production PostgreSQL where ddl-auto=update
 * does not always relax NOT NULL constraints on existing columns.
 */
@Slf4j
@Component
@Order(0)
public class DatabaseSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    public DatabaseSchemaMigration(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        relaxAuditLogPerformedByNotNull();
        backfillAuditLogPerformerNames();
        detachRemovedChatTablesFromUsers();
        createIndexes();
        normalizeUserEmails();
        reportDuplicateAccounts();
        createUniqueIndexes();
        widenResignationTextColumns();
        createSummaryEmailLog();
        createBonusAlertTable();
    }

    /** One row per employee per month once they have been told they lost the punctuality bonus. */
    private void createBonusAlertTable() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS punctuality_bonus_alert (
                        user_id BIGINT NOT NULL,
                        month VARCHAR(7) NOT NULL,
                        reason TEXT,
                        shift_date DATE,
                        sent_at TIMESTAMP NOT NULL,
                        PRIMARY KEY (user_id, month)
                    )""");
        } catch (Exception ex) {
            log.warn("Could not create punctuality_bonus_alert: {}", ex.getMessage());
        }
    }

    /** One row per daily attendance summary email, so HR can see who got it and why one failed. */
    private void createSummaryEmailLog() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS daily_summary_email_log (
                        id BIGSERIAL PRIMARY KEY,
                        run_id VARCHAR(40) NOT NULL,
                        run_trigger VARCHAR(20) NOT NULL,
                        shift_date DATE,
                        recipient VARCHAR(255) NOT NULL,
                        sent_ok BOOLEAN NOT NULL,
                        error TEXT,
                        tries INT,
                        sent_at TIMESTAMP NOT NULL
                    )""");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_summary_email_log_run ON daily_summary_email_log (run_trigger, sent_at)");
            // Keep about three months of history.
            jdbcTemplate.update("DELETE FROM daily_summary_email_log WHERE sent_at < now() - interval '90 days'");
        } catch (Exception ex) {
            log.warn("Could not create daily_summary_email_log: {}", ex.getMessage());
        }
    }

    /**
     * Older versions saved emails as typed ("Ali@Gmail.com "). Store them trimmed and lowercase, so
     * the same address can never exist twice in different capitalisation. A row that would collide
     * with another account is left alone and reported instead.
     */
    private void normalizeUserEmails() {
        try {
            int changed = jdbcTemplate.update("""
                    UPDATE users u SET email = lower(trim(u.email))
                    WHERE u.email <> lower(trim(u.email))
                      AND NOT EXISTS (SELECT 1 FROM users o
                                      WHERE o.id <> u.id AND lower(trim(o.email)) = lower(trim(u.email)))
                    """);
            if (changed > 0) log.info("Normalised {} user email(s) to lowercase", changed);
        } catch (Exception ex) {
            log.warn("Could not normalise user emails: {}", ex.getMessage());
        }
    }

    /**
     * Duplicates can't be merged automatically (each account may own attendance, payroll, leaves),
     * so they are listed by id for HR to resolve. Emails are not logged.
     */
    private void reportDuplicateAccounts() {
        try {
            jdbcTemplate.query("""
                    SELECT string_agg(id::text, ', ' ORDER BY id) AS ids FROM users
                    GROUP BY lower(trim(email)) HAVING count(*) > 1
                    """, rs -> {
                log.warn("Duplicate accounts share one email: user ids [{}]. Keep one and delete the others.", rs.getString("ids"));
            });
            jdbcTemplate.query("""
                    SELECT user_id, string_agg(id::text, ', ' ORDER BY id) AS ids FROM employee_profiles
                    GROUP BY user_id HAVING count(*) > 1
                    """, rs -> {
                log.warn("User {} has several employee profiles: profile ids [{}]", rs.getLong("user_id"), rs.getString("ids"));
            });
        } catch (Exception ex) {
            log.warn("Duplicate account check failed: {}", ex.getMessage());
        }
    }

    /**
     * The chat module is gone, but its tables may still hold rows pointing at users. Those foreign
     * keys would block deleting a user, so they are dropped. Chat rows themselves are left untouched.
     */
    private void detachRemovedChatTablesFromUsers() {
        try {
            jdbcTemplate.execute("""
                    DO $$
                    DECLARE r RECORD;
                    BEGIN
                      FOR r IN
                        SELECT c.conrelid::regclass AS tbl, c.conname
                        FROM pg_constraint c
                        WHERE c.contype = 'f'
                          AND c.confrelid = 'users'::regclass
                          AND c.conrelid::regclass::text IN ('chat_messages', 'conversation_members', 'conversations')
                      LOOP
                        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', r.tbl, r.conname);
                      END LOOP;
                    END $$;
                    """);
        } catch (Exception ex) {
            log.warn("Could not detach old chat tables from users: {}", ex.getMessage());
        }
    }

    private void createIndexes() {
        String[] statements = {
                "CREATE INDEX IF NOT EXISTS idx_attendance_date ON attendance (date)",
                "CREATE INDEX IF NOT EXISTS idx_attendance_user_date ON attendance (user_id, date)",
                "CREATE INDEX IF NOT EXISTS idx_payroll_user ON payroll (user_id)",
                "CREATE INDEX IF NOT EXISTS idx_payroll_period ON payroll (payroll_period_id)",
                "CREATE INDEX IF NOT EXISTS idx_leaves_user ON leaves (user_id)",
                "CREATE INDEX IF NOT EXISTS idx_leaves_status ON leaves (status)",
                "CREATE INDEX IF NOT EXISTS idx_leaves_attachment ON leaves (attachment_url)",
                "CREATE INDEX IF NOT EXISTS idx_notification_user_status ON notification (user_id, status)",
                "CREATE INDEX IF NOT EXISTS idx_notice_user ON notice (user_id)",
                "CREATE INDEX IF NOT EXISTS idx_correction_status ON attendance_correction_requests (status)",
                "CREATE INDEX IF NOT EXISTS idx_correction_user ON attendance_correction_requests (user_id)",
                "CREATE INDEX IF NOT EXISTS idx_users_last_seen ON users (last_seen_at)"
        };
        for (String statement : statements) {
            try {
                jdbcTemplate.execute(statement);
            } catch (Exception ex) {
                log.warn("Index not created [{}]: {}", statement, ex.getMessage());
            }
        }
    }

    /**
     * Database-level protection against double clicks and races. Each one fails harmlessly while
     * duplicate rows exist and is retried at every startup, so it applies once the data is cleaned up.
     */
    private void createUniqueIndexes() {
        String[] statements = {
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_attendance_user_date ON attendance (user_id, date)",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_payroll_user_period ON payroll (user_id, payroll_period_id)",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_payroll_period ON payroll_periods (lower(month), year, coalesce(department, ''))",
                // One account per email, whatever its capitalisation or stray spaces.
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_users_email_ci ON users (lower(trim(email)))",
                // One employee profile per account.
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_employee_profiles_user ON employee_profiles (user_id)"
        };
        for (String statement : statements) {
            try {
                jdbcTemplate.execute(statement);
            } catch (Exception ex) {
                log.warn("Unique index not created because duplicate rows exist [{}]", statement);
            }
        }
    }

    private void relaxAuditLogPerformedByNotNull() {
        try {
            jdbcTemplate.execute("ALTER TABLE audit_logs ALTER COLUMN performed_by DROP NOT NULL");
            log.info("audit_logs.performed_by is nullable (user delete can preserve audit history)");
        } catch (Exception ex) {
            log.debug("audit_logs.performed_by nullable migration skipped: {}", ex.getMessage());
        }
    }

    private void backfillAuditLogPerformerNames() {
        try {
            int updated = jdbcTemplate.update("""
                    UPDATE audit_logs al
                    SET performed_by_name = u.name
                    FROM users u
                    WHERE al.performed_by = u.id
                      AND (al.performed_by_name IS NULL OR al.performed_by_name = '')
                    """);
            if (updated > 0) {
                log.info("Backfilled performed_by_name on {} audit log row(s)", updated);
            }
        } catch (Exception ex) {
            log.debug("audit_logs.performed_by_name backfill skipped: {}", ex.getMessage());
        }
    }

    /** Resignation letters are often longer than 255 characters; older databases still cap them. */
    private void widenResignationTextColumns() {
        for (String column : new String[]{"reason", "hr_comments", "manager_comments"}) {
            try {
                jdbcTemplate.execute("ALTER TABLE resignations ALTER COLUMN " + column + " TYPE TEXT");
            } catch (Exception ex) {
                log.warn("Could not widen resignations.{}: {}", column, ex.getMessage());
            }
        }
    }
}
