package com.fruitmachine.backend.dispense.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** The threads of the first delivery of dispense commands: few, so that they never take more than two database connections. */
@Slf4j
@Configuration
public class DispenseExecutorConfig {
    public static final String EXECUTOR = "dispenseExecutor";

    @Bean(name = EXECUTOR)
    ThreadPoolTaskExecutor dispenseExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("dispense-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(500);
        // The command is already stored: the sweep of DispenseDispatcher delivers what does not fit here.
        executor.setRejectedExecutionHandler((task, pool) -> log.warn("Too many dispense commands at once; the sweep delivers this one"));
        executor.initialize();
        return executor;
    }
}
