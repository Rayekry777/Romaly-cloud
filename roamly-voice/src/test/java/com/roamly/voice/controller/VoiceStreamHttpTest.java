package com.roamly.voice.controller;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import com.roamly.voice.service.VoiceSessions;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.concurrent.CountDownLatch;

/** 走内置容器和实际控制器，验证客户端无需等整轮结束即可解析首行。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "server.address=127.0.0.1",
            "spring.data.redis.host=127.0.0.1",
            "voice.enabled=false",
            "spring.cloud.nacos.discovery.enabled=false",
            "management.health.redis.enabled=false"
        })
class VoiceStreamHttpTest {
    @LocalServerPort int port;
    @MockitoBean VoiceSessions sessions;

    @Test
    void firstEventReachesClientWhileProducerIsBlocked() throws Exception {
        String first = "{\"type\":\"stage\",\"seq\":1,\"payload\":\"查询中\"}";
        String last = "{\"type\":\"done\",\"seq\":2,\"payload\":{}}";
        var flushed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(sessions.stream("s", "t", 0)).thenReturn(output -> {
            output.write((first + "\n").getBytes(UTF_8));
            output.flush();
            flushed.countDown();
            try {
                if (!release.await(20, SECONDS)) throw new IOException("首行未被客户端确认");
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IOException(stopped);
            }
            output.write((last + "\n").getBytes(UTF_8));
            output.flush();
        });

        var uri = URI.create("http://127.0.0.1:" + port + "/v1/voice/sessions/s/turns/t/events?afterSeq=0");
        var client = (HttpURLConnection) uri.toURL().openConnection(java.net.Proxy.NO_PROXY);
        client.setRequestProperty("Accept", "application/x-ndjson");
        client.setConnectTimeout(3000);
        client.setReadTimeout(5000);
        try {
            client.connect();
            assertEquals(200, client.getResponseCode());
            assertTrue(flushed.await(3, SECONDS), "控制器未写出首条事件");
            assertEquals("no", client.getHeaderField("X-Accel-Buffering"));
            assertTrue(client.getContentType().startsWith("application/x-ndjson"));
            try (var lines = new BufferedReader(new InputStreamReader(client.getInputStream(), UTF_8))) {
                assertEquals(first, lines.readLine());
                release.countDown();
                assertEquals(last, lines.readLine());
            }
        } finally {
            release.countDown();
            client.disconnect();
        }
    }
}
