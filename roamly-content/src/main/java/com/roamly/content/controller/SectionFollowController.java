package com.roamly.content.controller;

import com.roamly.content.service.ContentSectionService;
import com.roamly.content.utils.converter.IdUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Manages the current consumer's official section follows. */
@RestController
@RequestMapping("/v1/users/me/section-follows")
@Tag(name = "分区关注")
@SecurityRequirement(name = "BearerAuth")
public class SectionFollowController {
    private final ContentSectionService service;
    public SectionFollowController(ContentSectionService service) { this.service = service; }

    @PutMapping("/{sectionId}")
    @Operation(summary = "关注官方分区", operationId = "followSection")
    @ApiResponses(@ApiResponse(responseCode = "204", description = "关注成功"))
    public ResponseEntity<Void> follow(
            @Parameter(description = "分区 ID", required = true) @PathVariable String sectionId) {
        service.follow(IdUtils.parse(sectionId, "sectionId"));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{sectionId}")
    @Operation(summary = "取消关注官方分区", operationId = "unfollowSection")
    @ApiResponses(@ApiResponse(responseCode = "204", description = "取消成功"))
    public ResponseEntity<Void> unfollow(
            @Parameter(description = "分区 ID", required = true) @PathVariable String sectionId) {
        service.unfollow(IdUtils.parse(sectionId, "sectionId"));
        return ResponseEntity.noContent().build();
    }
}
