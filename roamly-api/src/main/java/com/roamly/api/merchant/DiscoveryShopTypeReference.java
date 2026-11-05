package com.roamly.api.merchant;

import java.util.List;

/** Minimal root or direct-child shop-type fact for discovery validation. */
public record DiscoveryShopTypeReference(String id, String name, String parentId,
        List<DiscoveryShopTypeReference> children) {
    public DiscoveryShopTypeReference {
        children = children == null ? List.of() : List.copyOf(children);
    }
}
