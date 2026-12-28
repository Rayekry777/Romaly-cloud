package com.roamly.identity.service;

import com.roamly.api.identity.AgentHistory.*;
import com.roamly.identity.exception.BusinessException;
import com.roamly.identity.repository.AgentHistoryRepository;
import com.roamly.identity.repository.AgentHistoryRepository.Header;
import com.roamly.identity.repository.AgentHistoryRepository.Row;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/** 按登录用户管理历史，持久版本与短期会话版本互不替代。 */
@Service
@org.springframework.scheduling.annotation.EnableScheduling
public class AgentHistoryService {
    private static final String PREFIX = "roamly-cloud:voice:";
    private static final String UUID_PATTERN = "[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}";
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)https?://\\S+|(?:bearer\\s+|sk-)[\\w.=+/~-]+|[\\w.+-]+@[\\w.-]+|"
                    + "(?:密码|口令|验证码|核销码|券码|取件码|身份证|订单号|手机号|精确位置|我的地址|起点)[是为：:\\s]*[^。！？，,\\n]*|"
                    + "\\d{1,3}\\.\\d{4,}|\\d(?:[\\s-]*\\d){5,}[Xx]?|[\\p{Cc}&&[^\\n]]");
    private final AgentHistoryRepository repository;
    private final StringRedisTemplate redis;
    private final long retention;
    private final EpisodeRedis episodes;

    /** 保留窗口与长期偏好分开配置。 */
    public AgentHistoryService(AgentHistoryRepository repository, StringRedisTemplate redis, EpisodeRedis episodes,
            @Value("${ray.agent.history-retention-days:30}") int days) {
        if (days < 1 || days > 365) throw new IllegalArgumentException("history-retention-days");
        this.repository = repository;
        this.redis = redis;
        this.episodes = episodes;
        this.retention = Duration.ofDays(days).toMillis();
    }

    private static String clean(String raw, int limit) {
        if (raw == null) return "";
        String display = SENSITIVE.matcher(raw.strip()).replaceAll("[已隐藏]");
        return display.codePointCount(0, display.length()) <= limit ? display
                : display.substring(0, display.offsetByCodePoints(0, limit));
    }

    private static BusinessException invalid() {
        return BusinessException.badRequest("INVALID_CONVERSATION", "对话参数无效");
    }

    private static BusinessException conflict() {
        return BusinessException.conflict("CONVERSATION_CONFLICT", "对话已经更新，请刷新后重试");
    }

    private Header owned(long uid, String id, boolean lock) {
        if (id == null || !id.matches(UUID_PATTERN)) throw invalid();
        return repository.owned(uid, id, lock);
    }

    private static void expect(Header h, long expected) {
        if (h.revision() != expected) throw conflict();
    }

    /** 首问创建。未收到第一条问题的空壳不出现在列表。 */
    @Transactional
    public Conversation create(long uid, Create input) {
        long now = System.currentTimeMillis();
        Header h = repository.create(uid, input, now, now + retention);
        if (!h.city().equals(input.cityCode())) throw conflict();
        return h.view();
    }

    /** 联合游标仅定位记录，始终额外限定当前用户。 */
    public ConversationPage list(long uid, String cursor, int limit) {
        if (limit < 1 || limit > 50) throw invalid();
        long time = Long.MAX_VALUE;
        String id = "";
        if (cursor != null && !cursor.isBlank()) {
            if (!cursor.matches("[0-9]{1,16}:" + UUID_PATTERN)) throw invalid();
            time = Long.parseLong(cursor.substring(0, cursor.indexOf(':')));
            id = cursor.substring(cursor.indexOf(':') + 1);
        }
        List<Header> rows = repository.list(uid, time, id, limit + 1);
        Header last = rows.size() > limit ? rows.get(limit - 1) : null;
        return new ConversationPage(rows.stream().limit(limit).map(Header::view).toList(),
                last == null ? null : last.updated() + ":" + last.id());
    }

    /** 本页按展示顺序返回，游标是本页最早一条的位置。 */
    @Transactional(readOnly = true)
    public MessagePage messages(long uid, String id, Long before, int limit) {
        if (limit < 1 || limit > 50 || (before != null && before < 1)) throw invalid();
        Header h = owned(uid, id, false);
        List<Row> rows = repository.messages(h, before == null ? Long.MAX_VALUE : before, limit + 1, false);
        List<HistoryMessage> messages = new ArrayList<>(rows.stream().limit(limit).map(Row::view).toList());
        Collections.reverse(messages);
        return new MessagePage(h.view(), messages, rows.size() > limit ? messages.get(0).ordinal() : null);
    }

    /** 生成期间不允许改名推进版本，以免阻断在途回答。 */
    @Transactional
    public Conversation rename(long uid, String id, Rename input) {
        Header h = owned(uid, id, true);
        expect(h, input.expectedRevision());
        String title = clean(input.title(), 60);
        if (title.isBlank()) throw invalid();
        if (busy(h)) throw conflict();
        repository.rename(h, title);
        return owned(uid, id, false).view();
    }

    /** 撤销会话与未提交的确认能力，擦除消息，保留偏好和订单。 */
    @Transactional
    public void delete(long uid, String id, long version) {
        Header h = owned(uid, id, true);
        expect(h, version);
        erase(h, System.currentTimeMillis());
    }

    /** 删除同时阻断迟到的诊断写入，避免已删除会话在回放中重新出现。 */
    private static final org.springframework.data.redis.core.script.DefaultRedisScript<Long> ERASE_TRACE =
        new org.springframework.data.redis.core.script.DefaultRedisScript<>("""
            redis.call('set',KEYS[2],'1','EX',86400)
            local rows=redis.call('lrange',KEYS[1],0,99)
            for _,row in ipairs(rows) do
              if string.find(row,ARGV[1],1,true) then redis.call('lrem',KEYS[1],0,row) end
            end
            return 1
            """,Long.class);

    private void erase(Header h, long now) {
        String root="ai:cloud:eval:{episodes}:";
        String episode=java.util.UUID.nameUUIDFromBytes(("episode:"+h.id()).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        episodes.template().execute(ERASE_TRACE,java.util.List.of(root+"recent",root+"deleted:"+episode),episode);
        String index = PREFIX + "history:" + h.user() + ":" + h.id();
        Set<String> sessions = redis.opsForSet().members(index);
        if (sessions != null) {
            for (String sid : sessions) {
                if (!sid.matches(UUID_PATTERN)) continue;
                redis.delete(PREFIX + "{assistant-lease}:" + h.user() + ":" + sid);
                String base = PREFIX + "{" + sid + "}:";
                redis.delete(base + "state");
                redis.delete(base + "busy");
                redis.delete(base + "latest");
                Set<String> turns = redis.opsForSet().members(base + "history-turns");
                if (turns != null) for (String turn : turns) {
                    if (turn.matches("[A-Za-z0-9_-]{1,64}"))
                        redis.delete(List.of(base + "work:" + turn, base + "reply:" + turn,
                                base + "stop:" + turn, base + "events:" + turn, base + "compare:" + turn));
                }
                redis.delete(base + "history-turns");
            }
        }
        redis.delete(index);
        repository.erase(h, now);
    }

    /** 小批清理过期正文。所有读取和写入也单独判断过期时间。 */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    @Transactional
    public void cleanExpired() {
        long now = System.currentTimeMillis();
        for (Header h : repository.expired(now)) {
            if (h.city().isEmpty()) repository.purge(h.id(), now);
            else erase(h, now);
        }
    }

    /** 只用真实展示过的商家和筛选条件初始化新会话。 */
    @Transactional(readOnly = true)
    public Snapshot lookup(long uid, Lookup lookup) {
        Header h = owned(uid, lookup.conversationId(), false);
        expect(h, lookup.revision());
        Content latest = null;
        List<DisplayCard> shops = List.of();
        if (lookup.includeContext()) {
            for (Row row : repository.messages(h, Long.MAX_VALUE, 30, true)) {
                if (latest == null) latest = row.content();
                shops = row.content().cards().stream().filter(c -> "SHOP".equals(c.kind())).toList();
                if (!shops.isEmpty()) break;
            }
        }
        return new Snapshot(h.city(), h.revision(), h.generation(), latest, shops);
    }

    private boolean busy(Header h) {
        if (h.active() == null) return false;
        List<Row> previous = repository.turn(h, h.active());
        return previous.size() == 2 && previous.get(1).updated() > System.currentTimeMillis() - 90_000;
    }

    /** 同轮重试不分配新位置，只有明确替代的活动轮才能被下一轮打断。 */
    @Transactional
    public Accepted begin(long uid, Start input) {
        if (input.turnId() == null || !input.turnId().matches(com.roamly.api.identity.AgentHistory.KEY)
                || input.text() == null || input.text().isBlank() || input.text().length() > 300) throw invalid();
        Header h = owned(uid, input.conversationId(), true);
        String question = clean(input.text(), 300);
        List<Row> repeat = repository.turn(h, input.turnId());
        if (!repeat.isEmpty()) {
            if (!question.equals(repeat.get(0).content().text())) throw conflict();
            return new Accepted(h.revision(), h.generation(), false);
        }
        expect(h, input.revision());
        if (busy(h) && !h.active().equals(input.supersedesTurnId())) throw conflict();
        long now = System.currentTimeMillis();
        repository.start(h, input.turnId(), question, h.generation() == 0 ? clean(question, 24) : h.title(),
                now, now + retention);
        return new Accepted(h.revision() + 1, h.generation() + 1, true);
    }

    private static String reference(String id) {
        return id != null && id.matches("[1-9][0-9]{0,18}") ? id : null;
    }

    private static Content safe(Content value) {
        List<DisplayCard> cards = value.cards().stream().filter(Objects::nonNull)
                .filter(c -> c.kind() != null && Set.of("SHOP", "PRODUCT", "POST", "REVIEW").contains(c.kind())
                        && reference(c.id()) != null)
                .limit(20)
                .map(c -> new DisplayCard(c.kind(), c.id(), reference(c.shopId()), clean(c.title(), 100),
                        clean(c.detail(), 180), c.payAmount()))
                .toList();
        Filters f = value.filters();
        if (f != null) f = new Filters(f.people(), f.budget(), f.perHead(), f.mildOnly(), f.category(),
                reference(f.shopId()), reference(f.productId()));
        return new Content(clean(value.text(), 4000), cards, f);
    }

    /** 同代次递增写入可信片段。相同序号可以安全重试，迟到更新不会覆盖新回答。 */
    @Transactional
    public boolean save(long uid, Progress progress) {
        if (progress.content() == null || progress.seq() < 1 || progress.status() == null ||
                !Set.of("GENERATING", "DONE", "STOPPED", "FAILED").contains(progress.status())) throw invalid();
        Header h = owned(uid, progress.conversationId(), true);
        if (h.generation() != progress.generation()) throw conflict();
        if (!Objects.equals(h.active(), progress.turnId())) {
            var previous = repository.turn(h, progress.turnId());
            if (h.active() == null && previous.size() == 2
                    && previous.get(1).seq() == progress.seq()
                    && previous.get(1).status().equals(progress.status())) return true;
            throw conflict();
        }
        repository.save(h, progress, safe(progress.content()));
        return true;
    }
}
