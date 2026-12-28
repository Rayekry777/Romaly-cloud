package com.roamly.platform.controller.internal;

import com.roamly.infrastructure.security.ServiceRequestProof;
import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.repository.InternalRequestNonceRepository;
import com.roamly.platform.service.AiReleaseService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.security.PublicKey;
import java.time.Clock;
import java.util.*;

/** 仅信任明确配置的 voice 公钥。先验证原始载荷及防重放，再解码有界正文。 */
@Hidden
@RestController
public class AiSyncController {
    @org.springframework.beans.factory.annotation.Autowired
    private com.roamly.platform.service.AiEvaluationService evaluations;
    private final AiReleaseService service;
    private final InternalRequestNonceRepository nonces;
    private final Map<String, PublicKey> trusted;
    private final JsonMapper json = JsonMapper.builder().build();

    public AiSyncController(AiReleaseService service, InternalRequestNonceRepository nonces,
            @Value("${ROAMLY_AI_TRUSTED_KEYS:}") String keys) {
        this.service = service;
        this.nonces = nonces;
        var parsed = json.readTree(keys.isBlank() ? "{}" : keys);
        if (!parsed.isObject()) throw new IllegalArgumentException("Invalid AI trust map");
        var result = new HashMap<String, PublicKey>();
        for (var entry : parsed.properties()) {
            var value = entry.getValue();
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}")
                    || !"roamly-voice".equals(value.path("caller").asString())
                    || !value.path("scopes").isArray() || value.path("scopes").size() != 1
                    || !"platform.ai.sync".equals(value.path("scopes").get(0).asString()))
                throw new IllegalArgumentException("Invalid AI service scope");
            result.put(entry.getKey(), ServiceRequestProof.publicKey(value.path("publicKey").asString()));
        }
        trusted = Map.copyOf(result);
    }

    private static BusinessException denied() {
        return BusinessException.forbidden("AI_SERVICE_DENIED", "配置同步未授权");
    }

    /** 平台不接受外部会话、查询参数、额外上下文或未签名字段。 */
    @SuppressWarnings("unchecked")
    @PostMapping({"/internal/v1/ai/sync","/internal/v1/ai/evaluation"})
    public Map<String, Object> sync(HttpServletRequest request) throws IOException {
        String path = request.getRequestURI();
        boolean evaluation = "/internal/v1/ai/evaluation".equals(path);
        if (trusted.isEmpty() || (!evaluation && !"/internal/v1/ai/sync".equals(path)) || request.getQueryString() != null
                || request.getHeader("Authorization") != null || request.getHeader("TX_XID") != null
                || request.getHeader("Idempotency-Key") != null) throw denied();
        for (String header : List.of(ServiceRequestProof.TOKEN, ServiceRequestProof.CALLER,
                ServiceRequestProof.REQUEST_ID, "traceparent"))
            if (Collections.list(request.getHeaders(header)).size() != 1) throw denied();
        String token = request.getHeader(ServiceRequestProof.TOKEN);
        String caller = request.getHeader(ServiceRequestProof.CALLER);
        String[] fields = token.split("\\.", -1);
        if (!"roamly-voice".equals(caller) || fields.length != 5 || !trusted.containsKey(fields[1])) throw denied();
        var key = trusted.get(fields[1]);
        int max = evaluation ? 65536 : 8192;
        byte[] bytes = request.getInputStream().readNBytes(max + 1);
        if (bytes.length > max) throw denied();
        var signed = new ServiceRequestProof.Request("roamly-platform", caller, request.getMethod(), path, null,
                request.getHeader(ServiceRequestProof.REQUEST_ID), request.getHeader("traceparent"),
                null, null, null, bytes);
        var nonce = ServiceRequestProof.verify(token, key, signed, Clock.systemUTC());
        if (nonce == null || !nonces.claim(caller, nonce)) throw denied();
        Map<String, Object> body;
        try { body = json.readValue(bytes, Map.class); }
        catch (RuntimeException ignored) { throw denied(); }
        if (body == null) throw denied();
        return evaluation ? evaluations.exchange(body) : service.sync(body);
    }
}
