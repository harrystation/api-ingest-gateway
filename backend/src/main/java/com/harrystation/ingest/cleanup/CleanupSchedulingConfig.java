package com.harrystation.ingest.cleanup;

import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.scheduling.support.CronTrigger;

@Configuration
public class CleanupSchedulingConfig implements SchedulingConfigurer {

    private static final Logger log = LoggerFactory.getLogger(CleanupSchedulingConfig.class);
    private static final String DEFAULT_SCHEDULE = "0 30 2 * * *";
    private static final ZoneId UTC = ZoneId.of("UTC");

    private final RetentionCleanupService cleanupService;
    private final SystemConfigService configService;
    private final CleanupScheduleState scheduleState;

    public CleanupSchedulingConfig(
        RetentionCleanupService cleanupService,
        SystemConfigService configService,
        CleanupScheduleState scheduleState
    ) {
        this.cleanupService = cleanupService;
        this.configService = configService;
        this.scheduleState = scheduleState;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        String schedule = configService.getString(ConfigKeys.CLEANUP_SCHEDULE, DEFAULT_SCHEDULE);
        CronTrigger trigger;
        String active = schedule;
        try {
            trigger = new CronTrigger(schedule, UTC);
        } catch (IllegalArgumentException ex) {
            log.error("Invalid cleanup.schedule '{}', falling back to default '{}'", schedule, DEFAULT_SCHEDULE);
            active = DEFAULT_SCHEDULE;
            trigger = new CronTrigger(DEFAULT_SCHEDULE, UTC);
        }
        scheduleState.setActiveCron(active);
        registrar.addCronTask(new CronTask(cleanupService::runScheduled, trigger));
        log.info("Cleanup schedule registered: cron='{}', zone=UTC", active);
    }
}
