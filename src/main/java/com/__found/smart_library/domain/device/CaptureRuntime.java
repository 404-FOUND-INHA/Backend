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
    EcsClient captureEcs() {
        return EcsClient.builder()
                .overrideConfiguration(
                        ClientOverrideConfiguration.builder()
                                .apiCallTimeout(Duration.ofSeconds(8))
                                .build())
                .build();
    }

    @Bean
    Fleet captureFleet(
            EcsClient ecs,
            @Value("${device.capture.cluster:shelf-ocr}") String cluster,
            @Value("${device.capture.service:shelf-ocr}") String service,
            @Value("${device.capture.probe:http://shelf-ocr.libsync.internal:8080/ready}")
                    URI probe) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        return new Fleet() {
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

            @Override
            public boolean ready() {
                // The OCR server starts listening after model initialization.
                var req =
                        HttpRequest.newBuilder(probe).timeout(Duration.ofSeconds(3)).GET().build();
                try {
                    return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode()
                            == 204;
                } catch (java.io.IOException e) {
                    return false;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        };
    }

    interface Fleet {
        boolean target(int count);

        boolean ready();
    }
}
