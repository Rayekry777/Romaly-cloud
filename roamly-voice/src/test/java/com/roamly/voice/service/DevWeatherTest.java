package com.roamly.voice.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.voice.service.agent.AgentPolicy;
import com.roamly.voice.service.agent.PolicyFixture;
import java.net.http.*;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

/** 只使用固定样例和网络替身，不依赖供应商、账号或外网。 */
class DevWeatherTest {
    @Test void weatherDeadlineUsesOneRealSocketThenBacksOff() throws Exception {
        var count = new java.util.concurrent.atomic.AtomicInteger();
        try (var server = new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))) {
            var http = java.net.http.HttpClient.newHttpClient();
            var weather = new DevWeather(java.time.Clock.systemUTC(), request -> {
                count.incrementAndGet();
                var endpoint=java.net.URI.create("http://127.0.0.1:"+server.getLocalPort()+"/slow");
                return http.send(java.net.http.HttpRequest.newBuilder(endpoint)
                        .timeout(request.timeout().orElseThrow()).build(),
                        java.net.http.HttpResponse.BodyHandlers.ofString());
            });
            long start=System.nanoTime();
            org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                    () -> weather.get("610100",false,start+500_000_000L));
            long elapsed=System.nanoTime()-start;
            org.junit.jupiter.api.Assertions.assertTrue(elapsed>250_000_000L && elapsed<3_000_000_000L);
            org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                    () -> weather.get("610100",false,System.nanoTime()+800_000_000L));
            org.junit.jupiter.api.Assertions.assertEquals(1,count.get());
            org.junit.jupiter.api.Assertions.assertTrue(weather.cachedDescription("610100").isEmpty());
        }
    }

    private static final String FLAG = "VOICE_DEV_OPEN_METEO_ENABLED";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-12T03:10:00Z"), ZoneOffset.UTC);
    private static final String SAMPLE = """
            {"latitude":34.25,"longitude":108.94,"utc_offset_seconds":28800,
            "current_units":{"temperature_2m":"°C"},"current":{"time":"2026-11-12T11:00","weather_code":61,"temperature_2m":7.5},
            "daily_units":{"temperature_2m_min":"°C","temperature_2m_max":"°C"},
            "daily":{"time":["2026-11-12","2026-11-13","2026-11-14","2026-11-15"],"weather_code":[61,2,65,3],
            "temperature_2m_min":[2,3,3,5],"temperature_2m_max":[8,9,10,11]}}
            """;

    private static long deadline() { return System.nanoTime() + 5_000_000_000L; }

    @SuppressWarnings("unchecked")
    private static HttpResponse<String> reply(String body) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.body()).thenReturn(body);
        when(response.statusCode()).thenReturn(200);
        return response;
    }

    private static IntentModel configured(String value, String... profiles) {
        var env = new MockEnvironment();
        env.setActiveProfiles(profiles);
        if (value != null) env.setProperty(FLAG, value);
        var model = new IntentModel(null);
        model.configureDevWeather(env);
        return model;
    }

    @Test
    void requiresExplicitSwitchDevAndActiveTool() {
        for (var model : List.of(configured(null, "dev"), configured("false", "dev"), configured("true"),
                configured("true", "prod"), configured("true", "dev", "prod"), configured("true", "discovery")))
            assertNull(ReflectionTestUtils.getField(model, "devWeather"));
        var model = configured("true", "dev", "discovery");
        assertNotNull(ReflectionTestUtils.getField(model, "devWeather"));
        var runtime = mock(VoiceRuntime.class);
        ReflectionTestUtils.setField(model, "runtime", runtime);
        ReflectionTestUtils.setField(model, "devWeather", new DevWeather(CLOCK, request -> reply(SAMPLE)));
        when(runtime.policy()).thenReturn(PolicyFixture.ACTIVE);
        assertThrows(IllegalStateException.class, () -> model.weather("610100", false, deadline()));
        ReflectionTestUtils.setField(model, "enabled", true);
        assertEquals("西安", model.weather("610100", false, deadline()).city());
        when(runtime.policy()).thenReturn(AgentPolicy.BASIC);
        assertThrows(IllegalStateException.class, () -> model.weather("610100", false, deadline()));
        var noWeather = PolicyFixture.snapshot(2, PolicyFixture.snapshot(2).configJson()
                .replace("\"getWeather\"", "\"searchShops\""));
        when(runtime.policy()).thenReturn(AgentPolicy.decode(noWeather));
        assertThrows(IllegalStateException.class, () -> model.weather("610100", false, deadline()));
    }

    @Test
    void sharedFreshCityCacheSendsOnlyFixedCoordinatesAndNoCredentials() throws Exception {
        var transport = mock(DevWeather.Transport.class);
        var response = reply(SAMPLE);
        when(transport.get(any())).thenReturn(response);
        var weather = new DevWeather(CLOCK, transport);
        var now = weather.get("610100", false, deadline());
        assertTrue(now.description().contains("小雨 7.5℃"));
        assertTrue(now.description().contains("Open-Meteo"));
        assertTrue(now.description().contains("估算"));
        assertTrue(weather.get("610100", true, deadline()).description().contains("2026-11-13 多云 3~9℃"));
        assertThrows(IllegalArgumentException.class, () -> weather.get("000000", false, deadline()));
        verify(transport, times(1)).get(argThat(request -> request.uri().toString().startsWith(
                "https://api.open-meteo.com/v1/forecast?latitude=34.26&longitude=108.94&timezone=Asia%2FShanghai&")
                && request.headers().map().isEmpty() && request.bodyPublisher().isEmpty()
                && request.timeout().orElseThrow().toMillis() <= 2500));
    }

    @Test
    void rejectsStaleMismatchedInvalidOrFutureReports() {
        for (String sample : List.of(SAMPLE.replace("11:00", "10:00"), SAMPLE.replace("11:00", "11:40"),
                SAMPLE.replace("108.94", "120.16"), SAMPLE.replace("28800", "0"),
                SAMPLE.replace("11-15", "11-16"), SAMPLE.replace("61", "999"), SAMPLE.replace("°C", "°F"))) {
            var weather = new DevWeather(CLOCK, request -> reply(sample));
            assertThrows(IllegalStateException.class, () -> weather.get("610100", false, deadline()));
        }
    }

    @Test
    void timeoutRateLimitsCityWithoutFallingBackOrRetrying() throws Exception {
        var transport = mock(DevWeather.Transport.class);
        when(transport.get(any())).thenThrow(new HttpTimeoutException("fake"));
        var weather = new DevWeather(CLOCK, transport);
        assertThrows(IllegalStateException.class, () -> weather.get("610100", false, System.nanoTime()));
        verifyNoInteractions(transport);
        assertThrows(IllegalStateException.class, () -> weather.get("610100", false, deadline()));
        assertThrows(IllegalStateException.class, () -> weather.get("610100", true, deadline()));
        verify(transport, times(1)).get(any());
    }
}
