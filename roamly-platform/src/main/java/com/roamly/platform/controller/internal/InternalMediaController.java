package com.roamly.platform.controller.internal;

import com.roamly.platform.security.InternalMediaFilter;
import com.roamly.platform.service.BusinessMediaService;
import com.roamly.platform.service.ConsumerMediaService;

import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import com.roamly.api.platform.MerchantAvatarBindingCommand;
import com.roamly.api.platform.MerchantAvatarBindingSnapshot;
import com.roamly.api.platform.PostMediaQuery;
import com.roamly.api.platform.PostMediaSummary;
import com.roamly.api.platform.PostMediaBindingCommand;
import com.roamly.api.platform.PostMediaBindingSnapshot;
import com.roamly.api.platform.PostMediaOperationCommand;
import com.roamly.api.platform.ReviewMediaBindingCommand;
import com.roamly.api.platform.ReviewMediaBindingSnapshot;
import com.roamly.api.platform.ReviewMediaOperationCommand;
import com.roamly.api.platform.VoucherMediaQuery;
import com.roamly.api.platform.VoucherMediaBindingCommand;
import com.roamly.api.platform.VoucherMediaBindingSnapshot;
import com.roamly.api.platform.VoucherMediaCopyCommand;
import com.roamly.api.platform.VoucherMediaOperationCommand;
import com.roamly.api.platform.VoucherMediaSnapshot;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 仅供merchant编排调用的经营媒体权威命令与查询。 */
@RestController
@Tag(name = "内部经营媒体")
@SecurityRequirement(name = "ServiceIdentity")
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class InternalMediaController {
    private final BusinessMediaService service;
    private final ConsumerMediaService consumerMedia;

    public InternalMediaController(BusinessMediaService service, ConsumerMediaService consumerMedia) {
        this.service = service;
        this.consumerMedia = consumerMedia;
    }

    /** 为目标商品创建与源商品字节独立的私有媒体副本。 */
    @PostMapping(value = InternalMediaFilter.VOUCHER_COPY_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_copyVoucherMedia", summary = "幂等复制团购商品媒体")
    public VoucherMediaBindingSnapshot copyVoucherMedia(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody VoucherMediaCopyCommand command) {
        return service.copyVoucher(caller, idempotencyKey, command);
    }

    /** 供content按关系顺序读取动态展示所需媒体字段。 */
    @PostMapping(value = InternalMediaFilter.POST_SUMMARY_PATH,
            consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_postMediaSummaries", summary = "查询动态媒体摘要")
    public List<PostMediaSummary> postMediaSummaries(@Valid @RequestBody PostMediaQuery query) {
        return consumerMedia.postSummaries(query);
    }

    /** 供product按商品事实顺序读取已绑定的券媒体摘要。 */
    @PostMapping(value = InternalMediaFilter.PRODUCT_SUMMARY_PATH,
            consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_voucherMediaSummaries", summary = "查询团购商品媒体摘要")
    public VoucherMediaSnapshot voucherMediaSummaries(
            @PathVariable String productId,
            @Valid @RequestBody VoucherMediaQuery query) {
        return service.voucherSnapshot(productId, query);
    }

    /** product写本地商品事实前锁定完整券媒体目标集合。 */
    @PostMapping(value = InternalMediaFilter.VOUCHER_PREPARE_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_prepareVoucherMedia", summary = "幂等准备团购商品媒体")
    public VoucherMediaBindingSnapshot prepareVoucherMedia(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody VoucherMediaBindingCommand command) {
        return service.prepareVoucher(caller, idempotencyKey, command);
    }

    /** product本地事务提交后确认券媒体并清理旧对象。 */
    @PostMapping(value = InternalMediaFilter.VOUCHER_COMMIT_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_commitVoucherMedia", summary = "幂等提交团购商品媒体")
    public VoucherMediaBindingSnapshot commitVoucherMedia(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody VoucherMediaOperationCommand command) {
        return service.commitVoucher(caller, idempotencyKey, command);
    }

    /** product本地事务失败后释放本次新增券媒体。 */
    @PostMapping(value = InternalMediaFilter.VOUCHER_ROLLBACK_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_rollbackVoucherMedia", summary = "幂等回滚团购商品媒体")
    public VoucherMediaBindingSnapshot rollbackVoucherMedia(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody VoucherMediaOperationCommand command) {
        return service.rollbackVoucher(caller, idempotencyKey, command);
    }

    /** 返回指定券媒体操作的权威恢复状态。 */
    @PostMapping(value = InternalMediaFilter.VOUCHER_SNAPSHOT_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_voucherMediaBindingSnapshot", summary = "查询团购商品媒体操作状态")
    public VoucherMediaBindingSnapshot voucherMediaBindingSnapshot(
            @Valid @RequestBody VoucherMediaOperationCommand command) {
        return service.voucherBindingSnapshot(command);
    }

    /** content写本地事实前锁定完整动态媒体目标集合。 */
    @PostMapping(value = InternalMediaFilter.POST_PREPARE_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_preparePostMedia", summary = "幂等准备动态媒体")
    public PostMediaBindingSnapshot preparePostMedia(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody PostMediaBindingCommand command) {
        return consumerMedia.preparePost(caller, idempotencyKey, command);
    }

    /** content本地事务提交后确认动态媒体并清理旧对象。 */
    @PostMapping(value = InternalMediaFilter.POST_COMMIT_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_commitPostMedia", summary = "幂等提交动态媒体")
    public PostMediaBindingSnapshot commitPostMedia(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody PostMediaOperationCommand command) {
        return consumerMedia.commitPost(caller, idempotencyKey, command);
    }

    /** content本地事务失败后释放本次新增动态媒体。 */
    @PostMapping(value = InternalMediaFilter.POST_ROLLBACK_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_rollbackPostMedia", summary = "幂等回滚动态媒体")
    public PostMediaBindingSnapshot rollbackPostMedia(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody PostMediaOperationCommand command) {
        return consumerMedia.rollbackPost(caller, idempotencyKey, command);
    }

    /** 返回指定动态媒体操作的权威恢复状态。 */
    @PostMapping(value = InternalMediaFilter.POST_SNAPSHOT_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_postMediaSnapshot", summary = "查询动态媒体操作状态")
    public PostMediaBindingSnapshot postMediaSnapshot(@Valid @RequestBody PostMediaOperationCommand command) {
        return consumerMedia.snapshotPost(command);
    }

    /** 准备点评目标媒体并保留旧绑定，等待merchant本地事务结果。 */
    @PostMapping(value = InternalMediaFilter.REVIEW_PREPARE_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_prepareReviewMedia", summary = "幂等准备点评媒体")
    public ReviewMediaBindingSnapshot prepareReviewMedia(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ReviewMediaBindingCommand command) {
        return consumerMedia.prepare(caller, idempotencyKey, command);
    }

    /** merchant点评事务提交后确认绑定并清理旧媒体。 */
    @PostMapping(value = InternalMediaFilter.REVIEW_COMMIT_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_commitReviewMedia", summary = "幂等提交点评媒体")
    public ReviewMediaBindingSnapshot commitReviewMedia(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ReviewMediaOperationCommand command) {
        return consumerMedia.commit(caller, idempotencyKey, command);
    }

    /** merchant点评事务失败后释放本次新增媒体。 */
    @PostMapping(value = InternalMediaFilter.REVIEW_ROLLBACK_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_rollbackReviewMedia", summary = "幂等回滚点评媒体")
    public ReviewMediaBindingSnapshot rollbackReviewMedia(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ReviewMediaOperationCommand command) {
        return consumerMedia.rollback(caller, idempotencyKey, command);
    }

    /** 返回指定点评媒体操作的权威恢复状态。 */
    @PostMapping(value = InternalMediaFilter.REVIEW_SNAPSHOT_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_reviewMediaSnapshot", summary = "查询点评媒体操作状态")
    public ReviewMediaBindingSnapshot reviewMediaSnapshot(
            @Valid @RequestBody ReviewMediaOperationCommand command) {
        return consumerMedia.snapshot(command);
    }

    @PostMapping(value = InternalMediaFilter.RENEW_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_validateAndRenewApplication",
            summary = "幂等校验并续租入驻草稿媒体")
    public ApplicationMediaSnapshot validateAndRenew(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ApplicationMediaCommand command) {
        return service.validateAndRenewApplication(caller, idempotencyKey, command);
    }

    @PostMapping(value = InternalMediaFilter.BIND_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_bindApplication",
            summary = "幂等绑定入驻申请媒体")
    public ApplicationMediaSnapshot bind(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ApplicationMediaCommand command) {
        return service.bindApplication(caller, idempotencyKey, command);
    }

    @PostMapping(value = InternalMediaFilter.SNAPSHOT_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_applicationSnapshot",
            summary = "查询入驻申请媒体权威快照")
    public ApplicationMediaSnapshot snapshot(@Valid @RequestBody ApplicationMediaCommand command) {
        return service.applicationSnapshot(command);
    }

    /** 绑定新头像但保留旧头像，等待merchant本地账号引用提交。 */
    @PostMapping(value = InternalMediaFilter.AVATAR_BIND_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_prepareMerchantAvatarBinding",
            summary = "幂等准备商户头像绑定")
    public MerchantAvatarBindingSnapshot prepareMerchantAvatar(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody MerchantAvatarBindingCommand command) {
        return service.prepareMerchantAvatar(caller, idempotencyKey, command);
    }

    /** merchant本地账号引用提交后，释放旧头像并触发对象清理。 */
    @PostMapping(value = InternalMediaFilter.AVATAR_RELEASE_PATH, consumes = "application/json", produces = "application/json")
    @Operation(operationId = "InternalMediaController_releasePreviousMerchantAvatar",
            summary = "幂等释放商户旧头像")
    public MerchantAvatarBindingSnapshot releasePreviousMerchantAvatar(
            @RequestAttribute("roamly.service.caller") String caller,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody MerchantAvatarBindingCommand command) {
        return service.releasePreviousMerchantAvatar(caller, idempotencyKey, command);
    }

    /** 返回申请归属校验后的私有媒体字节和权威响应元数据。 */
    @GetMapping(InternalMediaFilter.CONTENT_PATH)
    @Operation(operationId = "InternalMediaController_applicationContent",
            summary = "读取入驻申请已绑定私有媒体")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "读取成功", content = @Content(mediaType = "image/*")),
        @ApiResponse(responseCode = "404", description = "媒体不存在"),
        @ApiResponse(responseCode = "503", description = "对象存储不可用")
    })
    public ResponseEntity<byte[]> content(@PathVariable String applicationId, @PathVariable String mediaId) {
        BusinessMediaService.BusinessMediaContent content =
                service.readApplicationContent(applicationId, mediaId);
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(content.filename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.mimeType()))
                .contentLength(content.content().length)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(content.content());
    }

    /** 返回已绑定到指定券的封面或详情图片。 */
    @GetMapping(InternalMediaFilter.PRODUCT_CONTENT_PATH)
    @Operation(operationId = "InternalMediaController_productContent",
            summary = "读取已绑定团购商品媒体")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "读取成功", content = @Content(mediaType = "image/*")),
        @ApiResponse(responseCode = "404", description = "媒体不存在或归属不匹配"),
        @ApiResponse(responseCode = "503", description = "对象存储不可用")
    })
    public ResponseEntity<byte[]> productContent(@PathVariable String productId, @PathVariable String mediaId) {
        BusinessMediaService.BusinessMediaContent content = service.readVoucherContent(productId, mediaId);
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(content.filename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.mimeType()))
                .contentLength(content.content().length)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(content.content());
    }
}
