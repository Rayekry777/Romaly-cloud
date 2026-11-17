package com.roamly.merchant.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.roamly.merchant.entity.ShopType;
import com.roamly.merchant.mapper.ShopTypeMapper;
import com.roamly.merchant.service.ShopTypeService;
import com.roamly.merchant.vo.ShopTypeTreeVO;
import com.roamly.merchant.vo.ShopTypeVO;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ShopTypeServiceImpl implements ShopTypeService {
    private final ShopTypeMapper shopTypeMapper;

    public ShopTypeServiceImpl(ShopTypeMapper shopTypeMapper) {
        this.shopTypeMapper = shopTypeMapper;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ShopTypeVO> list() {
        return entities().stream().map(ShopTypeServiceImpl::toView).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ShopTypeTreeVO> tree() {
        List<ShopType> types = entities();
        return types.stream()
                .filter(type -> type.getParentId() == null)
                .map(root -> new ShopTypeTreeVO(
                        root.getId().toString(),
                        root.getName(),
                        root.getIcon(),
                        types.stream()
                                .filter(child -> Objects.equals(child.getParentId(), root.getId()))
                                .map(ShopTypeServiceImpl::toView)
                                .toList()))
                .toList();
    }

    private List<ShopType> entities() {
        return shopTypeMapper.selectList(new LambdaQueryWrapper<ShopType>()
                .orderByAsc(ShopType::getSort));
    }

    private static ShopTypeVO toView(ShopType type) {
        return new ShopTypeVO(
                type.getId().toString(),
                type.getName(),
                type.getIcon(),
                type.getSort(),
                type.getParentId() == null ? null : type.getParentId().toString());
    }
}
