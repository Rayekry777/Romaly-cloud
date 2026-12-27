package com.roamly.voice.controller;

import com.roamly.voice.result.Result;
import com.roamly.voice.service.HomePicksService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.*;

/** 本人首页精选。游客继续使用公开门店列表。 */
@RestController
@Tag(name = "消费者语音助手")
@SecurityRequirement(name = "BearerAuth")
@lombok.RequiredArgsConstructor
public class HomePicksController {
    private final HomePicksService picks;

    @GetMapping("/v1/voice/home-picks")
    @Operation(operationId = "listVoiceHomePicks", summary = "按城市、偏好与时段精选最多两家店")
    public Result<HomePicksService.Picks> list(
            @Parameter(description = "当前城市六位代码") @RequestParam("cityCode")
            @Pattern(regexp = "[0-9]{6}") String cityCode,
            jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        return Result.ok(picks.get(cityCode));
    }
}
