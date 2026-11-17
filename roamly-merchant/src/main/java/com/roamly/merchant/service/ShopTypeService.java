package com.roamly.merchant.service;

import com.roamly.merchant.vo.ShopTypeTreeVO;
import com.roamly.merchant.vo.ShopTypeVO;
import java.util.List;

public interface ShopTypeService {
    List<ShopTypeVO> list();
    List<ShopTypeTreeVO> tree();
}
