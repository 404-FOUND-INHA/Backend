package com.__found.smart_library.domain.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.ecs.EcsClient;

class ExternalCaptureTest {
    @Test
    void externalModeProbesReadinessAndNeverControlsEcs() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var status = new AtomicInteger(503);
        server.createContext("/ready", response -> {
            response.sendResponseHeaders(status.get(), -1);
            response.close();
        });
        server.start();
        try {
            new ApplicationContextRunner().withUserConfiguration(CaptureRuntime.class)
                    .withPropertyValues("device.capture.enabled=true", "ocr.server.mode=EXTERNAL",
                            "ocr.server.url=http://127.0.0.1:" + server.getAddress().getPort())
                    .run(context -> {
                        assertThat(context).doesNotHaveBean(EcsClient.class);
                        var fleet = context.getBean(CaptureRuntime.Fleet.class);
                        assertThat(fleet.target(1)).isTrue();
                        assertThat(fleet.ready()).isFalse();
                        status.set(204);
                        assertThat(fleet.ready()).isTrue();
                        assertThat(fleet.target(0)).isTrue();
                        assertThat(fleet.ready()).isTrue();
                    });
        } finally {
            server.stop(0);
        }
    }
}
