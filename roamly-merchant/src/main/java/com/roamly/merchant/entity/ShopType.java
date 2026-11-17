package com.roamly.merchant.entity;

import com.baomidou.mybatisplus.annotation.TableName;

@TableName("shop_type")
public class ShopType {
    private Long id;
    private Long parentId;
    private String name;
    private String icon;
    private Integer sort;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getParentId() { return parentId; }
    public void setParentId(Long parentId) { this.parentId = parentId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getIcon() { return icon; }
    public void setIcon(String icon) { this.icon = icon; }
    public Integer getSort() { return sort; }
    public void setSort(Integer sort) { this.sort = sort; }
}
