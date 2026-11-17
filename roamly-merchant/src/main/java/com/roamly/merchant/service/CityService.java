package com.roamly.merchant.service;

import com.roamly.merchant.vo.CityVO;
import java.util.List;

public interface CityService {
    List<CityVO> listEnabled();
}
