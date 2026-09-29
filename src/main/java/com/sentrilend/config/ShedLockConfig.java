package com.sentrilend.config;

import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

/**
 * Makes @Scheduled jobs safe to run across more than one application
 * instance. Without this, ScoringScheduler and PortfolioSnapshotScheduler
 * would both fire on every instance at 1:00/1:30 AM, duplicating every side
 * effect (see the "shedlock" migration and the annotations on those two
 * schedulers). Uses the same Postgres datasource as everything else — no
 * new infrastructure, just one lock table.
 */
@Configuration
@EnableSchedulerLock(defaultLockAtMostFor = "PT10M")
public class ShedLockConfig {

    @Bean
    public LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(dataSource);
    }
}
