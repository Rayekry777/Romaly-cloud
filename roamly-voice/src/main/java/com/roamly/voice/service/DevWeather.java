package com.roamly.voice.service;

import com.google.gson.*;
import com.roamly.voice.service.agent.AgentPort.Weather;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** 仅用于个人非商业测试。天气码按 Open-Meteo WMO 表中文转述，只发送固定城市中心。 */
final class DevWeather {
    private static final ZoneOffset CHINA = ZoneOffset.ofHours(8);
    private static final Map<String, City> CITIES = Map.of(
            "610100", new City("西安", 34.26, 108.94),
            "330100", new City("杭州", 30.27, 120.16),
            "630100", new City("西宁", 36.62, 101.78));

    private record City(String name, double latitude, double longitude) {
        URI endpoint() {
            return URI.create("https://api.open-meteo.com/v1/forecast?latitude=" + latitude
                    + "&longitude=" + longitude + "&timezone=Asia%2FShanghai&temperature_unit=celsius"
                    + "&current=temperature_2m,weather_code"
                    + "&daily=weather_code,temperature_2m_min,temperature_2m_max&forecast_days=4");
        }
    }

    @FunctionalInterface
    interface Transport {
        HttpResponse<String> get(HttpRequest request) throws IOException, InterruptedException;
    }

    private record Report(Instant observed, Weather current, Weather forecast) {
        boolean fresh(Instant now) {
            return !observed.isBefore(now.minusSeconds(1800)) && !observed.isAfter(now.plusSeconds(120))
                    && observed.atOffset(CHINA).toLocalDate().equals(now.atOffset(CHINA).toLocalDate());
        }
    }
    private record Entry(Instant expires, Report report) {}

    private final Map<City, Entry> cache = new HashMap<>();
    private final Clock clock;
    private final Transport transport;

    DevWeather(Clock clock, Transport transport) {
        this.clock = clock;
        this.transport = transport;
    }

    String cachedDescription(String code) {
        City city = CITIES.get(code);
        if (city == null) return "";
        Instant now = clock.instant();
        synchronized (cache) {
            Entry entry = cache.get(city);
            return entry != null && entry.report() != null && now.isBefore(entry.expires())
                    && entry.report().fresh(now) ? entry.report().current().description() : "";
        }
    }

    Weather get(String code, boolean forecast, long deadline) {
        City city = CITIES.get(code);
        if (city == null) throw new IllegalArgumentException("unsupported weather city");
        long timeout = Math.min(2500, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
        if (timeout < 100 || Thread.currentThread().isInterrupted()) throw unavailable();
        Instant now = clock.instant();
        synchronized (cache) {
            var cached = cache.get(city);
            if (cached != null && now.isBefore(cached.expires())) {
                if (cached.report() == null || !cached.report().fresh(now)) throw unavailable();
                return forecast ? cached.report().forecast() : cached.report().current();
            }
            // 缓存未命中时先占用五分钟窗口，防止并发、异常或超时触发额外请求。
            cache.put(city, new Entry(now.plusSeconds(300), null));
        }
        try {
            var request = HttpRequest.newBuilder(city.endpoint()).GET()
                    .timeout(Duration.ofMillis(timeout)).build();
            var response = transport.get(request);
            if (response.statusCode() != 200 || response.body().length() > 32768
                    || System.nanoTime() >= deadline) throw unavailable();
            var report = parse(city, JsonParser.parseString(response.body()).getAsJsonObject());
            Instant received = clock.instant();
            if (!report.fresh(received)) throw unavailable();
            synchronized (cache) {
                cache.put(city, new Entry(received.plusSeconds(600), report));
            }
            return forecast ? report.forecast() : report.current();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | RuntimeException failed) {
            throw unavailable();
        }
    }

    private static Report parse(City city, JsonObject json) {
        if (json.get("utc_offset_seconds").getAsInt() != CHINA.getTotalSeconds()
                || !near(json, "latitude", city.latitude()) || !near(json, "longitude", city.longitude())
                || !"°C".equals(json.getAsJsonObject("current_units").get("temperature_2m").getAsString()))
            throw unavailable();
        var current = json.getAsJsonObject("current");
        String time = current.get("time").getAsString();
        var local = LocalDateTime.parse(time);
        String conditions = conditions(current.get("weather_code")) + " " + degrees(current.get("temperature_2m")) + "℃";
        var daily = json.getAsJsonObject("daily");
        var units = json.getAsJsonObject("daily_units");
        for (String key : List.of("temperature_2m_min", "temperature_2m_max"))
            if (!"°C".equals(units.get(key).getAsString())) throw unavailable();
        StringJoiner next = new StringJoiner("，");
        for (int i = 0; i < 4; i++) {
            LocalDate date = local.toLocalDate().plusDays(i);
            if (!date.toString().equals(daily.getAsJsonArray("time").get(i).getAsString())) throw unavailable();
            var low = degrees(daily.getAsJsonArray("temperature_2m_min").get(i));
            var high = degrees(daily.getAsJsonArray("temperature_2m_max").get(i));
            if (low.compareTo(high) > 0) throw unavailable();
            next.add(date + " " + conditions(daily.getAsJsonArray("weather_code").get(i)) + " " + low + "~" + high + "℃");
        }
        String source = "（Open-Meteo 市中心模型估算，中文转述，CC BY 4.0 https://open-meteo.com/en/licence）";
        String reported = time.replace('T', ' ') + " 北京时间，模型时刻";
        return new Report(local.toInstant(CHINA), new Weather(city.name(), reported, conditions + source),
                new Weather(city.name(), reported, "预报 " + next + source));
    }

    private static boolean near(JsonObject obj, String key, double expected) {
        return Math.abs(obj.get(key).getAsDouble() - expected) <= 0.25;
    }

    private static java.math.BigDecimal degrees(JsonElement value) {
        if (!value.getAsJsonPrimitive().isNumber()) throw unavailable();
        var temp = value.getAsBigDecimal();
        if (temp.scale() < 0 || temp.scale() > 2 || temp.abs().doubleValue() > 70) throw unavailable();
        return temp;
    }

    private static String conditions(JsonElement value) {
        if (!value.getAsJsonPrimitive().isNumber()) throw unavailable();
        return switch (value.getAsBigDecimal().intValueExact()) {
            case 0 -> "晴";
            case 1 -> "大部晴朗";
            case 2 -> "多云";
            case 3 -> "阴";
            case 45, 48 -> "雾";
            case 51, 53, 55 -> "毛毛雨";
            case 56, 57, 66, 67 -> "冻雨";
            case 61 -> "小雨";
            case 63 -> "中雨";
            case 65 -> "大雨";
            case 71, 73, 75, 77 -> "降雪";
            case 80, 81, 82 -> "阵雨";
            case 85, 86 -> "阵雪";
            case 95, 97 -> "雷暴";
            case 96, 99 -> "雷暴伴冰雹";
            default -> throw unavailable();
        };
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("weather unavailable");
    }
}
