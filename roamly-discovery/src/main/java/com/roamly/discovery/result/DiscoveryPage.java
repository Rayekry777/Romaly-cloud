package com.roamly.discovery.result;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** Standard page-number result. */
@Schema(name = "PageResult", description = "标准页码分页结果")
public record DiscoveryPage<T>(List<T> items, int page, int size, long total) {
    public DiscoveryPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
