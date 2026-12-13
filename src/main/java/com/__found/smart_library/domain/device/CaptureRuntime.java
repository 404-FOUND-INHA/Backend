package com.__found.smart_library.domain.device;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.services.ecs.EcsClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "device.capture.enabled", havingValue = "true")
class CaptureRuntime {
    @Bean
    @ConditionalOnProperty(name = "ocr.server.mode", havingValue = "FARGATE", matchIfMissing = true)
    EcsClient captureEcs() {
        return EcsClient.builder()
                .overrideConfiguration(
                        ClientOverrideConfiguration.builder()
                                .apiCallTimeout(Duration.ofSeconds(8))
                                .build())
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "ocr.server.mode", havingValue = "EXTERNAL")
    Fleet externalFleet(@Value("${ocr.server.url}") URI endpoint) {
        if (!"http".equals(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || !endpoint.getRawPath().isEmpty()
                || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null) {
            throw new IllegalArgumentException("OCR_SERVER_URL must be an HTTP origin without a path");
        }
        return new ExternalFleet(endpoint.resolve("/ready"));
    }

    @Bean
    @ConditionalOnProperty(name = "ocr.server.mode", havingValue = "FARGATE", matchIfMissing = true)
    Fleet captureFleet(
            EcsClient ecs,
            @Value("${device.capture.cluster:shelf-ocr}") String cluster,
            @Value("${device.capture.service:shelf-ocr}") String service,
            @Value("${device.capture.probe:${ocr.server.url:http://shelf-ocr.libsync.internal:8080}/ready}")
                    URI probe) {
        return new ExternalFleet(probe) {
            @Override
            public boolean target(int count) {
                var result = ecs.describeServices(b -> b.cluster(cluster).services(service));
                if (!result.failures().isEmpty() || result.services().size() != 1)
                    throw new IllegalStateException("OCR ECS service unavailable");
                var current = result.services().get(0);
                if (current.desiredCount() != count) {
                    ecs.updateService(b -> b.cluster(cluster).service(service).desiredCount(count));
                    return false;
                }
                return current.runningCount() == count && current.pendingCount() == 0;
            }
        };
    }

    private static class ExternalFleet implements Fleet {
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        private final HttpRequest probe;

        ExternalFleet(URI url) {
            probe = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(3)).GET().build();
        }

        @Override
        public boolean target(int count) {
            // 외부 서버의 수명은 점검 회차와 독립적이다.
            return true;
        }

        @Override
        public boolean ready() {
            try {
                return http.send(probe, HttpResponse.BodyHandlers.discarding()).statusCode() == 204;
            } catch (java.io.IOException e) {
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    interface Fleet {
        boolean target(int count);

        boolean ready();
    }
}
