package com.medcollect;

import java.io.IOException;
import java.time.Clock;
import java.util.concurrent.Executor;

import jakarta.servlet.MultipartConfigElement;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(AppSettings.class)
public class MedCollectApplication {
    public static void main(String[] args) {
        SpringApplication.run(MedCollectApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    MultipartConfigElement multipartConfig(MultipartProperties properties, OriginalFiles originals) throws IOException {
        var config = properties.createMultipartConfig();
        if (!Support.trim(config.getLocation()).isBlank()) return config;
        return new MultipartConfigElement(originals.uploadDirectory().toString(), config.getMaxFileSize(),
                config.getMaxRequestSize(), config.getFileSizeThreshold());
    }

    @Bean
    Executor workExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(3);
        executor.setMaxPoolSize(3);
        executor.setQueueCapacity(12);
        executor.setThreadNamePrefix("medcollect-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(15);
        return executor;
    }

    @Bean
    Executor parseExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix("medcollect-parse-");
        executor.setAwaitTerminationSeconds(15);
        return executor;
    }
}
