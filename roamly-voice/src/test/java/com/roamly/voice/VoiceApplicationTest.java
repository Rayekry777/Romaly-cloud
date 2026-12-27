package com.roamly.voice;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.*;

/** 禁用真实外部服务，验证独立装配、错误信封和运行时文档。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.data.redis.host=127.0.0.1",
            "springdoc.api-docs.enabled=true",
            "voice.enabled=false",
            "spring.cloud.nacos.discovery.enabled=false",
            "management.health.redis.enabled=false"
        })
class VoiceApplicationTest {
    @LocalServerPort int port;

    @Test
    void dashScopeDependenciesLoadWithoutNetwork() {
        assertNotNull(new com.alibaba.dashscope.audio.asr.recognition.Recognition());
        assertNotNull(new com.alibaba.dashscope.aigc.generation.Generation());
        assertNotNull(
                com.alibaba.dashscope.audio.ttsv2.SpeechSynthesisParam.builder()
                        .model("cosyvoice-v2")
                        .voice("longwan_v2")
                        .apiKey("fixture")
                        .format(
                                com.alibaba.dashscope.audio.ttsv2.SpeechSynthesisAudioFormat
                                        .PCM_16000HZ_MONO_16BIT)
                        .build());
    }

    @Test
    void endpointsAndFeatureFlag() throws Exception {
        var client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port;
        var docs =
                client.send(
                        HttpRequest.newBuilder(URI.create(base + "/v3/api-docs")).build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(200, docs.statusCode());
        assertTrue(docs.body().contains("listVoiceHomePicks"));
        assertTrue(docs.body().contains("streamVoiceTurn"));
        assertTrue(docs.body().contains("cancelVoiceTurn"));
        var contract =
                tools.jackson.databind.json.JsonMapper.builder().build().readTree(docs.body());
        assertEquals(
                "bearer",
                contract.path("components")
                        .path("securitySchemes")
                        .path("BearerAuth")
                        .path("scheme")
                        .asString());
        for (String op :
                new String[] {
                    "openVoiceSession", "sendVoiceTurn", "getVoiceTurn", "closeVoiceSession"
                }) assertTrue(docs.body().contains(op));
        var reply =
                client.send(
                        HttpRequest.newBuilder(URI.create(base + "/v1/voice/sessions"))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(503, reply.statusCode());
        assertTrue(reply.body().contains("VOICE_DISABLED"));
    }
}
