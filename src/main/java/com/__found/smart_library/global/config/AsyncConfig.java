package com.__found.smart_library.global.config;

import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 회차 가치평가 비동기 실행용 스레드풀. 외부 JEV 호출 비용을 통제하려고 스레드 1개로 평가를 한 회차씩 순서대로 실행한다
 * (단일 서버 기준). 서버를 내릴 때는 진행 중인 평가를 잠시 기다리고, 끝나지 못한 평가는 다음 기동 때 실패 처리한다.
 */
@Configuration
@EnableAsync
@EnableScheduling   // 멈춘 평가 정리(EvaluationRunReaper)용. 다른 스케줄 작업은 없다.
public class AsyncConfig {

    public static final String EVALUATION_EXECUTOR = "evaluationExecutor";

    @Bean(EVALUATION_EXECUTOR)
    public ThreadPoolTaskExecutor evaluationExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("evaluation-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(20);
        return executor;
    }
}
