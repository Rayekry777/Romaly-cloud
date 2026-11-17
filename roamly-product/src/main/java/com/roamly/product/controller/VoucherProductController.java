package com.roamly.product.controller;

import com.roamly.product.result.Result;
import com.roamly.product.result.ErrorResult;
import com.roamly.product.service.VoucherProductService;
import com.roamly.product.utils.converter.IdUtils;
import com.roamly.product.vo.VoucherProductDetailVO;
import com.roamly.product.vo.VoucherProductVO;
import com.roamly.product.service.VoucherProductMediaService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Exposes the monolith-compatible public voucher product reads. */
@Validated
@RestController
@Tag(name = "团购商品")
public class VoucherProductController {
    private final VoucherProductService service;
    private final VoucherProductMediaService media;

    public VoucherProductController(VoucherProductService service, VoucherProductMediaService media) {
        this.service = service;
        this.media = media;
    }

    @GetMapping("/v1/shops/{shopId}/voucher-products")
    @SecurityRequirements
    @Operation(summary = "查询商户团购商品", operationId = "listShopVoucherProducts")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true))
    public Result<List<VoucherProductVO>> listByShop(
            @Parameter(description = "门店 ID", required = true) @PathVariable String shopId,
            @Parameter(description = "公开接口仅支持 ON_SALE")
            @RequestParam(required = false) @Size(max = 16) String status) {
        return Result.ok(service.listByShop(IdUtils.parse(shopId, "shopId"), status));
    }

    @GetMapping("/v1/voucher-products/{productId}")
    @SecurityRequirements
    @Operation(summary = "查询团购商品详情", operationId = "getVoucherProduct")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "查询成功", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "404", description = "商品不存在或不可公开")})
    public Result<VoucherProductDetailVO> get(
            @Parameter(description = "商品 ID", required = true) @PathVariable String productId) {
        return Result.ok(service.getDetail(IdUtils.parse(productId, "productId")));
    }

    @GetMapping("/v1/voucher-products/{productId}/media/{mediaId}/content")
    @SecurityRequirements
    @Operation(summary = "读取团购商品图片", operationId = "getVoucherProductMediaContent")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "读取成功",
                content = @Content(mediaType = "image/*")),
        @ApiResponse(responseCode = "400", description = "商品或媒体ID无效",
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "404", description = "图片不存在或不可公开",
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "500", description = "服务器内部错误",
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = ErrorResult.class))),
        @ApiResponse(responseCode = "503", description = "对象存储或媒体服务暂不可用",
                content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                        schema = @Schema(implementation = ErrorResult.class)))})
    public ResponseEntity<byte[]> content(@PathVariable String productId, @PathVariable String mediaId) {
        var content = media.content(
                IdUtils.parse(productId, "productId"), IdUtils.parse(mediaId, "mediaId"));
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(content.filename(), StandardCharsets.UTF_8).build();
        byte[] bytes = content.content();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.mimeType()))
                .contentLength(bytes.length)
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(bytes);
    }
}
