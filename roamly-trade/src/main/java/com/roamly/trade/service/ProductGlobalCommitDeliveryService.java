package com.roamly.trade.service;

import com.roamly.trade.client.ProductGlobalOutcomeGateway;
import com.roamly.trade.repository.ProductGlobalCommitDeliveryRepository;

import java.time.Duration;
import org.springframework.stereotype.Service;

/**
 * Delivers trade's explicit post-transaction commit proof to product and retains failures.
 * Product remains authoritative for releasing its own UNKNOWN Outbox rows.
 */
@Service
public class ProductGlobalCommitDeliveryService {
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(5);
    private static final int BATCH_SIZE = 20;
    private final ProductGlobalCommitDeliveryRepository repository;
    private final ProductGlobalOutcomeGateway gateway;

    public ProductGlobalCommitDeliveryService(ProductGlobalCommitDeliveryRepository repository,
            ProductGlobalOutcomeGateway gateway) {
        this.repository = repository;
        this.gateway = gateway;
    }

    /** Registers an obligation in the same branch so rollback removes it and commit exposes it. */
    public void registerInGlobalBranch(String xid, String sourceEventId) {
        repository.registerInGlobalBranch(xid, sourceEventId);
    }

    /**
     * Attempts the low-latency callback after Seata returned success and durably retains failure.
     */
    public void confirmAfterGlobalCommit(String xid) {
        if (xid == null || xid.isBlank()) return;
        RuntimeException failure = null;
        try {
            repository.ensure(xid);
        } catch (RuntimeException exception) {
            failure = exception;
        }
        try {
            gateway.markCommitted(xid);
            try {
                repository.confirmImmediately(xid);
            } catch (RuntimeException exception) {
                if (failure == null) failure = exception;
                else failure.addSuppressed(exception);
            }
        } catch (RuntimeException exception) {
            if (failure == null) failure = exception;
            else failure.addSuppressed(exception);
            try {
                repository.deferImmediately(xid, exception.getClass().getSimpleName(), RETRY_DELAY);
            } catch (RuntimeException persistenceFailure) {
                failure.addSuppressed(persistenceFailure);
            }
        }
        if (failure != null) throw failure;
    }

    /** Discovers missed callbacks and processes one bounded leased batch. */
    public DeliveryResult dispatchBatch() {
        int discovered = repository.discoverCommitted();
        int processed = 0;
        int confirmed = 0;
        int retained = 0;
        while (processed < BATCH_SIZE) {
            ProductGlobalCommitDeliveryRepository.Delivery delivery = repository.claimNext(LEASE);
            if (delivery == null) break;
            processed++;
            try {
                gateway.markCommitted(delivery.xid());
                if (repository.confirm(delivery)) confirmed++;
                else retained++;
            } catch (RuntimeException exception) {
                repository.defer(delivery, exception.getClass().getSimpleName(), RETRY_DELAY);
                retained++;
            }
        }
        return new DeliveryResult(discovered, processed, confirmed, retained);
    }

    /** Bounded scheduler result without XIDs or credential-bearing details. */
    public record DeliveryResult(int discovered, int processed, int confirmed, int retained) {}
}
