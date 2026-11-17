package com.roamly.discovery.service;

import com.roamly.discovery.client.ProductDiscoverySnapshotClient;
import com.roamly.discovery.client.MerchantDiscoveryReferenceClient;

import com.roamly.discovery.repository.DiscoveryBootstrapRepository;

import com.roamly.api.discovery.DiscoveryProductSnapshot;
import com.roamly.api.discovery.DiscoveryShopSnapshot;
import com.roamly.api.discovery.DiscoverySnapshotPage;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Pulls authority snapshots in restartable keyset pages and calibrates local display projections. */
@Service
public class DiscoveryBootstrapService {
    private static final int MAX_PAGES = 1_000_000;
    private final MerchantDiscoveryReferenceClient merchant;
    private final ProductDiscoverySnapshotClient product;
    private final DiscoveryBootstrapRepository repository;
    private final int pageSize;

    public DiscoveryBootstrapService(MerchantDiscoveryReferenceClient merchant,
            ProductDiscoverySnapshotClient product, DiscoveryBootstrapRepository repository,
            @Value("${ray.discovery.bootstrap.page-size:200}") int pageSize) {
        if (pageSize < 1 || pageSize > 500) throw new IllegalArgumentException("bootstrap page size must be 1..500");
        this.merchant = merchant;
        this.product = product;
        this.repository = repository;
        this.pageSize = pageSize;
    }

    /** 完成门店与商品两个权威源的全量校准；任一来源失败时保留其断点供下次续跑。 */
    public Summary calibrate() {
        SourceResult shops = shops();
        SourceResult products = products();
        return new Summary(shops, products);
    }

    /** 从merchant权威游标继续校准门店投影。 */
    SourceResult shops() {
        DiscoveryBootstrapRepository.Run run = repository.open(
                DiscoveryBootstrapRepository.SHOP_PROJECTION, DiscoveryBootstrapRepository.MERCHANT);
        int pages = 0;
        long applied = 0;
        while (true) {
            if (++pages > MAX_PAGES) throw new IllegalStateException("shop bootstrap page limit exceeded");
            DiscoverySnapshotPage<DiscoveryShopSnapshot> page = merchant.shops(
                    run.cursor(), pageSize, requestId(), traceparent());
            validateShops(page, run.cursor());
            repository.applyShops(run, page.items(), page.nextAfterId());
            applied += page.items().size();
            run = run.advance(page.nextAfterId());
            if (!page.hasMore()) {
                return new SourceResult(run.runId(), pages, applied, repository.completeShops(run));
            }
        }
    }

    /** 从product权威游标继续校准商品投影。 */
    SourceResult products() {
        DiscoveryBootstrapRepository.Run run = repository.open(
                DiscoveryBootstrapRepository.PRODUCT_PROJECTION, DiscoveryBootstrapRepository.PRODUCT);
        int pages = 0;
        long applied = 0;
        while (true) {
            if (++pages > MAX_PAGES) throw new IllegalStateException("product bootstrap page limit exceeded");
            DiscoverySnapshotPage<DiscoveryProductSnapshot> page = product.products(
                    run.cursor(), pageSize, requestId(), traceparent());
            validateProducts(page, run.cursor());
            repository.applyProducts(run, page.items(), page.nextAfterId());
            applied += page.items().size();
            run = run.advance(page.nextAfterId());
            if (!page.hasMore()) {
                return new SourceResult(run.runId(), pages, applied, repository.completeProducts(run));
            }
        }
    }

    private void validateShops(DiscoverySnapshotPage<DiscoveryShopSnapshot> page, long cursor) {
        if (page == null) throw new IllegalStateException("merchant snapshot missing");
        long previous = cursor;
        var ids = new HashSet<Long>();
        for (DiscoveryShopSnapshot value : page.items()) {
            if (value == null || value.shopId() <= previous || !ids.add(value.shopId())
                    || value.aggregateVersion() < 0 || value.occurredAt() == null
                    || value.name() == null || value.name().isBlank() || value.typeId() <= 0
                    || value.categoryId() < 1 || value.categoryId() > 2
                    || value.categoryName() == null || value.categoryName().isBlank()
                    || value.typeName() == null || value.typeName().isBlank()
                    || value.cityCode() == null || value.cityCode().isBlank()
                    || value.images() == null || value.address() == null || value.address().isBlank()
                    || value.status() == null || value.status().isBlank()
                    || value.sold() < 0 || value.comments() < 0
                    || value.score() < 0 || value.score() > 50) {
                throw new IllegalStateException("invalid merchant discovery snapshot");
            }
            previous = value.shopId();
        }
        validatePage(page.items(), cursor, previous, page.nextAfterId(), page.hasMore());
    }

    private void validateProducts(DiscoverySnapshotPage<DiscoveryProductSnapshot> page, long cursor) {
        if (page == null) throw new IllegalStateException("product snapshot missing");
        long previous = cursor;
        var ids = new HashSet<Long>();
        for (DiscoveryProductSnapshot value : page.items()) {
            if (value == null || value.productId() <= previous || !ids.add(value.productId())
                    || value.shopId() <= 0 || value.aggregateVersion() < 0 || value.occurredAt() == null
                    || value.productType() == null || value.productType().isBlank()
                    || value.soldCount() < 0 || value.availableStock() < 0
                    || value.reviewStatus() == null || value.reviewStatus().isBlank()) {
                throw new IllegalStateException("invalid product discovery snapshot");
            }
            previous = value.productId();
        }
        validatePage(page.items(), cursor, previous, page.nextAfterId(), page.hasMore());
    }

    private void validatePage(List<?> items, long cursor, long lastId, long next, boolean hasMore) {
        if (items.size() > pageSize || next != (items.isEmpty() ? cursor : lastId)
                || hasMore && (items.isEmpty() || items.size() != pageSize)) {
            throw new IllegalStateException("invalid discovery snapshot page");
        }
    }

    private static String requestId() {
        return "discovery-bootstrap-" + UUID.randomUUID();
    }

    private static String traceparent() {
        return "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
    }

    public record SourceResult(String runId, int pages, long applied, int removed) {}
    public record Summary(SourceResult shops, SourceResult products) {}
}
