package com.roamly.merchant.result;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(name="PageResult",description="标准页码分页结果")
public record PageResult<T>(List<T> items,int page,int size,long total) {
    public PageResult { items=items==null ? List.of():List.copyOf(items); }
}
