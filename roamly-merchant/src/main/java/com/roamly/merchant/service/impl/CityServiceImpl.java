package com.roamly.merchant.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.roamly.merchant.entity.City;
import com.roamly.merchant.mapper.CityMapper;
import com.roamly.merchant.service.CityService;
import com.roamly.merchant.vo.CityVO;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CityServiceImpl implements CityService {
    private final CityMapper cityMapper;

    public CityServiceImpl(CityMapper cityMapper) {
        this.cityMapper = cityMapper;
    }

    @Override
    @Transactional(readOnly = true)
    public List<CityVO> listEnabled() {
        return cityMapper.selectList(new LambdaQueryWrapper<City>()
                        .eq(City::getStatus, 1)
                        .orderByAsc(City::getSort, City::getId))
                .stream()
                .map(city -> new CityVO(city.getCode(), city.getName()))
                .toList();
    }
}
