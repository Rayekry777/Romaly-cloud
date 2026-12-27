package com.roamly.gateway.config;

import com.roamly.gateway.security.GatewayTrafficPolicy;

import java.io.IOException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpHeaders;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Loads reviewed operation-level ownership, with literal routes ahead of variable templates. */
@Configuration
public class ExactRoutes {
    private static final Set<String> OWNERS = Set.of("identity", "merchant", "platform", "content", "product",
            "trade", "finance", "support", "discovery", "voice");

    public record Operation(String method, String path, String operationId, String owner) {}

    /** Rejects duplicate or wildcard operations at startup; no prefix fallback is installed. */
    @Bean
    public RouteLocator operationRoutes(RouteLocatorBuilder builder, Environment environment,
            GatewayTrafficPolicy trafficPolicy) throws IOException {
        List<Operation> operations;
        try (var stream = new ClassPathResource("routes/operations.json").getInputStream()) {
            operations = JsonMapper.builder().build().readValue(stream, new TypeReference<List<Operation>>() {});
        }
        var parser = new PathPatternParser();
        operations = operations.stream().sorted(Comparator.comparing(o -> parser.parse(o.path()),
                org.springframework.web.util.pattern.PathPattern.SPECIFICITY_COMPARATOR)).toList();
        var keys = new HashSet<String>();
        var ids = new HashSet<String>();
        var routes = builder.routes();
        for (var operation : operations) {
            if (!OWNERS.contains(operation.owner()) || !operation.path().startsWith("/v1/")
                    || operation.path().contains("*") || !keys.add(operation.method()+" "+operation.path())
                    || !ids.add(operation.operationId())) {
                throw new IllegalStateException("Invalid operation ownership: "+operation.operationId());
            }
            String uri = environment.getProperty("ray.gateway.services."+operation.owner(), "lb://roamly-"+operation.owner());
            routes.route(operation.operationId(), r -> r.method(HttpMethod.valueOf(operation.method()))
                .and().path(false, "/api"+operation.path(), operation.path())
                .filters(f -> f.rewritePath("^/api(?<segment>/.*)", "${segment}")
                        .filter(trafficPolicy.forRoute(operation.operationId())))
                .uri(uri));
        }
        String voice = environment.getProperty("ray.gateway.services.voice", "lb://roamly-voice");
        routes.route("voice-websocket", route -> route.method(HttpMethod.GET)
                .and().header(HttpHeaders.UPGRADE, "(?i)websocket")
                .and().path(false, "/api/v1/voice/ws", "/v1/voice/ws")
                .filters(filters -> filters.rewritePath("^/api(?<segment>/.*)", "${segment}")
                        .filter(trafficPolicy.forRoute("voice-websocket")))
                .uri(websocketUri(voice)));
        String platform = environment.getProperty("ray.gateway.services.platform", "lb://roamly-platform");
        String websocketPlatform = websocketUri(platform);
        routes.route("merchant-websocket", route -> route.method(HttpMethod.GET)
                .and().header(HttpHeaders.UPGRADE, "(?i)websocket")
                .and().path(false, "/api/v1/merchant/ws", "/v1/merchant/ws")
                .filters(filters -> filters.rewritePath("^/api(?<segment>/.*)", "${segment}")
                        .filter(trafficPolicy.forRoute("merchant-websocket")))
                .uri(websocketPlatform));
        routes.route("public-consumer-media-content", route -> route.method(HttpMethod.GET)
                .and().path(false, "/media/user/{purpose}/{ownerUserId}/{year}/{month}/{filename}")
                .filters(filters -> filters.filter(
                        trafficPolicy.forRoute("public-consumer-media-content")))
                .uri(platform));
        if (environment.getProperty("ray.gateway.docs.enabled", Boolean.class, false)) {
            for (String owner : OWNERS.stream().sorted().toList()) {
                String uri = environment.getProperty("ray.gateway.services." + owner,
                        "lb://roamly-" + owner);
                routes.route("docs-" + owner, route -> route.method(HttpMethod.GET)
                        .and().path(false, "/v3/api-docs/" + owner)
                        .filters(filters -> filters.setPath("/v3/api-docs"))
                        .uri(uri));
            }
        }
        return routes.build();
    }

    static String websocketUri(String serviceUri) {
        if (serviceUri.startsWith("http://")) return "ws://" + serviceUri.substring(7);
        if (serviceUri.startsWith("https://")) return "wss://" + serviceUri.substring(8);
        if (serviceUri.startsWith("lb://")) return "lb:ws://" + serviceUri.substring(5);
        throw new IllegalStateException("Unsupported platform service URI for WebSocket");
    }
}
