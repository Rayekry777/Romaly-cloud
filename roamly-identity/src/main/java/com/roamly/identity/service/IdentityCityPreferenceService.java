package com.roamly.identity.service;

import com.roamly.identity.client.IdentityProfileDependencies;

import com.roamly.identity.transaction.IdentityCityPreferenceTransaction;

import com.roamly.identity.dto.CityPreferenceUpdateDTO;
import com.roamly.identity.security.CurrentUserProvider;
import org.springframework.stereotype.Service;

/** 消费者HTTP门禁先行，启用城市权威查询成功后写入本人已有资料。 */
@Service
public class IdentityCityPreferenceService {
    private final IdentityProfileDependencies dependencies;
    private final CurrentUserProvider current;
    private final IdentityCityPreferenceTransaction transaction;
    public IdentityCityPreferenceService(IdentityProfileDependencies dependencies,CurrentUserProvider current,
            IdentityCityPreferenceTransaction transaction) { this.dependencies=dependencies; this.current=current; this.transaction=transaction; }
    /** 保留单体Service城市验证先于资料读取的顺序，不新增默认城市回退。 */
    public void update(CityPreferenceUpdateDTO request) {
        dependencies.requireEnabledCity(request.cityCode());
        transaction.update(current.requireUserId(),request.cityCode());
    }
}
