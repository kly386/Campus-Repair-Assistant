package com.example.campusrepair.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 定时任务总开关与调度线程池
 *
 * @Description ① @EnableScheduling 让 Spring 识别 @Scheduled 注解；
 *              ② 课件第 10/17 页指出 @Scheduled 默认单线程，慢任务会拖住其他任务，
 *                 这里显式配一个 2 线程调度池，做到快慢任务隔离、优雅停机。
 * @Author 开璐瑶
 * @Date 2026-11-30
 * @Version 1.0
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {

    /**
     * Bean 名固定为 taskScheduler，Spring 的 ScheduledAnnotationBeanPostProcessor
     * 会自动找到它来执行所有 @Scheduled 方法，而不是用默认单线程调度器。
     */
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("dispatch-timer-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(30);
        scheduler.initialize();
        return scheduler;
    }
}
