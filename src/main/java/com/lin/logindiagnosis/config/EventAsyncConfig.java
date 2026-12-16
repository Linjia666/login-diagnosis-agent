package com.lin.logindiagnosis.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

// 登录事件自动处理线程池：事件接收后的异步处理、启动扫描、reprocess 都提交到这里跑
// 为什么独立：接收接口要尽快回 2xx（发送器在等），自动建单会调 planner，自动 execute 会多轮调 LLM，
// 同步跑会把接收接口/启动过程堵住；用 Spring 自带的 ThreadPoolTaskExecutor，不引新依赖
@Configuration
public class EventAsyncConfig {

    // 线程池 bean 名：LoginEventProcessor 按这个名字注入
    public static final String EXECUTOR_BEAN = "eventAutoTaskExecutor";

    @Bean(name = EXECUTOR_BEAN)
    public ThreadPoolTaskExecutor eventAutoTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("event-auto-");
        // 容器管理生命周期：afterPropertiesSet 会自动 initialize，这里不重复调用
        return executor;
    }
}
