package com.ray.service;

import com.ray.vo.ShopTypeTreeVO;
import com.ray.vo.ShopTypeVO;
import java.util.List;

public interface ShopTypeService {
    List<ShopTypeVO> list();
    List<ShopTypeTreeVO> tree();
}
