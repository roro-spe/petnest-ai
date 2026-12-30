package com.petnest.admin;

import java.time.Duration;
import java.time.Instant;
import org.quartz.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
public class RuntimeScheduler {
    @Bean
    JobDetail dependencySampleJob() {
        return JobBuilder.newJob(DependencySample.class)
                .withIdentity("dependency-sample", "petnest")
                .storeDurably()
                .build();
    }

    @Bean
    Trigger dependencySampleTrigger(JobDetail dependencySampleJob) {
        return TriggerBuilder.newTrigger()
                .withIdentity("dependency-sample-minute", "petnest")
                .forJob(dependencySampleJob)
                .withSchedule(CronScheduleBuilder.cronSchedule("0 * * * * ?")
                        .withMisfireHandlingInstructionDoNothing())
                .build();
    }

    @DisallowConcurrentExecution
    public static class DependencySample implements Job {
        @Autowired private DependencyStatusService dependencies;
        @Autowired private StringRedisTemplate redis;
        @Value("${petnest.session.namespace:local}") private String namespace;

        @Override
        public void execute(JobExecutionContext context) throws JobExecutionException {
            try {
                Instant scheduledAt = context.getScheduledFireTime().toInstant();
                var status = dependencies.status();
                // 按预定的触发时刻去重，重启或多个实例同一分钟运行也只保留一份快照。
                redis.opsForValue().setIfAbsent("petnest:" + namespace + ":runtime:dependencies:" + scheduledAt.getEpochSecond(),
                        "database=" + status.get("database") + ",redis=" + status.get("redis"), Duration.ofHours(1));
            } catch (org.springframework.dao.DataAccessException e) {
                throw new JobExecutionException("Cannot persist dependency sample");
            }
        }
    }
}

