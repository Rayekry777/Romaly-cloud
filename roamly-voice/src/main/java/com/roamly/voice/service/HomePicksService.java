package com.roamly.voice.service;

import com.roamly.voice.exception.BusinessException;
import com.roamly.voice.client.AgentMemoryClient;
import com.roamly.voice.client.Catalog;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 从本城公开候选选两家。只读已获准的偏好与天气缓存，不开启推理或交易。 */
@Service
@lombok.RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
public class HomePicksService {
    private final BusinessTools tools;
    private final Catalog.Search search;
    private final AgentMemoryClient memory;
    private final VoiceRuntime runtime;
    private final IntentModel model;
    @Value("${voice.enabled:false}") private boolean enabled;

    @Schema(description = "首页只读推荐。价格均为分，空值表示暂无可用信息")
    public record Pick(String shopId, String name, String cover, String category, Double score,
            Long avgPriceCents, String voucherTitle, Long voucherPriceCents, String reason) {}

    public record Picks(String cityCode, String mode, Instant generatedAt, List<Pick> items) {
        public Picks { items = List.copyOf(items); }
    }

    record Candidate(String id, String name, String images, String category, boolean meal,
                     Integer score, Long avg, String offer, Long amount) {}
    private record Match(Pick pick, int weight, boolean personal) {}

    /** 登录用户读取本人推荐，关闭学习、策略不可用时只用公开信息。 */
    public Picks get(String city) {
        if (!enabled) throw new BusinessException(503, "VOICE_DISABLED", "助手暂未开放");
        String user = tools.user();
        var policy = runtime.current();
        Map<String, String> preferences = Map.of();
        if (policy.config().enabled() && policy.permits("readPreferences")) {
            try {
                preferences = memory.read(tools.bearer(), policy.config().memory().retentionDays());
            } catch (RuntimeException unavailable) {
                log.warn("[首页精选] 偏好读取不可用，使用同城排序");
            }
        }
        List<Candidate> candidates = new ArrayList<>();
        for (int category : List.of(1, 2)) {
            var items = search.find(city, category, null, "RECOMMENDED", 1, 20, null, null).data().items();
            for (var found : items) {
                var s = found.shop();
                var vouchers = found.vouchers();
                var best = vouchers == null || vouchers.isEmpty() ? null : vouchers.get(0);
                candidates.add(new Candidate(s.id(), s.name(), s.images(),
                        Objects.requireNonNullElse(found.typeName(), Objects.toString(found.categoryName(), "")),
                        category == 1, s.score(), s.avgPrice(), best == null ? null : best.title(),
                        best == null ? null : best.payAmount()));
            }
        }
        if (runtime.current() != policy || preferences.containsKey("__disabled")) preferences = Map.of();
        return rank(city, candidates, preferences, model.cachedWeather(city), Instant.now());
    }

    private static boolean within(Long yuan, String budget) {
        if (yuan == null || yuan <= 0 || budget == null) return false;
        return switch (budget) {
            case "50元以下" -> yuan < 50;
            case "50–100元" -> yuan >= 50 && yuan < 100;
            case "100–200元" -> yuan >= 100 && yuan < 200;
            case "200元以上" -> yuan >= 200;
            default -> false;
        };
    }

    static Picks rank(String city, List<Candidate> candidates, Map<String, String> preferences,
                      String weather, Instant now) {
        int hour = now.atZone(ZoneId.of("Asia/Shanghai")).getHour();
        boolean mealTime = hour >= 7 && hour < 10 || hour >= 11 && hour < 14 || hour >= 17 && hour < 21;
        Map<String, Match> byShop = new LinkedHashMap<>();
        boolean wet = weather.contains("雨") || weather.contains("雪");
        for (var item : candidates) {
            String tags = item.category + " " + item.name;
            boolean liked = false, less = false;
            for (var e : preferences.entrySet()) {
                if (!e.getKey().isBlank() && tags.contains(e.getKey())) {
                    liked |= "多推荐".equals(e.getValue());
                    less |= "少推荐".equals(e.getValue());
                }
            }
            boolean fits = within(item.avg, preferences.get("人均预算"));
            boolean indoors = wet && tags.matches(".*(电影|影院|影城|桌游|手作|咖啡|烘焙).*");
            boolean timely = mealTime == item.meal;
            int weight = (liked ? 120 : 0) + (fits ? 65 : 0) - (less ? 200 : 0)
                    + (indoors ? 40 : 0) + (timely ? 24 : 0) + Objects.requireNonNullElse(item.score, 0);
            String reason = liked ? "符合你的品类偏好" : fits ? "人均符合常用预算"
                    : indoors ? "雨雪天，适合室内小聚" : timely && item.meal ? "饭点好去处"
                    : item.category.isBlank() ? "同城探索" : item.category;
            var pick = new Pick(item.id, item.name, Objects.toString(item.images, "").split(",", 2)[0].strip(),
                    item.category, item.score == null ? null : item.score / 10.0,
                    item.avg == null ? null : Math.multiplyExact(item.avg, 100L), item.offer, item.amount, reason);
            byShop.putIfAbsent(item.id, new Match(pick, weight, liked || fits || less));
        }
        var ranked = new ArrayList<>(byShop.values());
        ranked.sort(Comparator.comparingInt(Match::weight).reversed());
        if (ranked.size() > 2) {
            for (int j = 2; j < ranked.size() && ranked.get(j).weight == ranked.get(1).weight; j++) {
                if (ranked.get(0).pick.category.equals(ranked.get(1).pick.category)
                        && !ranked.get(j).pick.category.equals(ranked.get(0).pick.category)) {
                    Collections.swap(ranked, 1, j);
                    break;
                }
            }
        }
        return new Picks(city, ranked.stream().anyMatch(Match::personal) ? "PERSONALIZED" : "CITY",
                now, ranked.stream().limit(2).map(Match::pick).toList());
    }
}
