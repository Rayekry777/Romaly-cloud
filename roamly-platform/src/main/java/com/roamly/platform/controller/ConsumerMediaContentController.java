package com.roamly.platform.controller;

import com.roamly.platform.service.ConsumerMediaService;

import io.swagger.v3.oas.annotations.Hidden;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** 提供与单体静态资源处理器一致的消费者媒体公开读取路径。 */
@Hidden
@RestController
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class ConsumerMediaContentController {
    private final ConsumerMediaService service;

    public ConsumerMediaContentController(ConsumerMediaService service) {
        this.service = service;
    }

    /** 仅按固定六段路径读取存在且未删除的消费者媒体。 */
    @GetMapping("/media/user/{purpose}/{ownerUserId}/{year}/{month}/{filename}")
    public ResponseEntity<byte[]> content(
            @PathVariable String purpose,
            @PathVariable String ownerUserId,
            @PathVariable String year,
            @PathVariable String month,
            @PathVariable String filename) {
        String path = "/media/user/" + purpose + "/" + ownerUserId + "/" + year + "/" + month + "/" + filename;
        var content = service.readPublic(path);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.mimeType()))
                .contentLength(content.content().length)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(7)).cachePublic())
                .header("X-Content-Type-Options", "nosniff")
                .body(content.content());
    }
}
