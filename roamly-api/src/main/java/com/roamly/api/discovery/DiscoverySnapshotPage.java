package com.roamly.api.discovery;

import java.util.List;

/** One bounded keyset page from a source owner. */
public record DiscoverySnapshotPage<T>(List<T> items, long nextAfterId, boolean hasMore) {
    public DiscoverySnapshotPage {
        items = items == null ? List.of() : List.copyOf(items);
        if (nextAfterId < 0) throw new IllegalArgumentException("nextAfterId must not be negative");
    }
}
