package com.roamly.trade.service;

import com.roamly.trade.repository.MerchantOrderQueryRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.result.PageResult;
import com.roamly.api.merchant.MerchantAuthority;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 验证商户订单按权威门店读取，状态精确过滤与校验顺序不变。 */
class MerchantOrderQueryTest {
    private final TradeAuthorityGateway gateway = mock(TradeAuthorityGateway.class);
    private final MerchantOrderQueryRepository repository = mock(MerchantOrderQueryRepository.class);
    private final MerchantOrderQueryService service = new MerchantOrderQueryService(gateway, repository);

    @Test void invalidPaginationSkipsAuthorityAndStorage() {
        for (int[] page : new int[][]{{0,20},{1,0},{1,101}})
            assertEquals("INVALID_PAGE", assertThrows(BusinessException.class, () -> service.list(null, page[0], page[1])).code());
        verifyNoInteractions(gateway, repository);
    }

    @Test void businessDenialAndUnavailableAuthorityNeverReachOrderStorage() {
        for (int status : new int[]{401,403,409,503}) {
            doThrow(new BusinessException(status, "DENIED", "denied")).when(gateway).requireMerchantOrderReader();
            assertEquals(status, assertThrows(BusinessException.class, () -> service.list("INVALID",1,20)).status());
        }
        verifyNoInteractions(repository);
    }

    @Test void usesOnlyCurrentShopAndPreservesSixExactStatesIncludingRefunding() {
        when(gateway.requireMerchantOrderReader()).thenReturn(new MerchantAuthority("7","MANAGER","ACTIVE","3",List.of("merchant:order:read")));
        for (String status : new String[]{"PENDING_PAYMENT","PAID","CANCELED","COMPLETED","REFUNDING","REFUNDED"}) {
            var result = new PageResult<com.roamly.trade.vo.VoucherOrderVO>(List.of(),2,1,6);
            when(repository.list(3L,status,2,1)).thenReturn(result);
            assertSame(result, service.list(" " + status.toLowerCase(java.util.Locale.ROOT) + " ",2,1));
            verify(repository).list(3L,status,2,1);
        }
        when(repository.list(3L,null,1,20)).thenReturn(new PageResult<>(List.of(),1,20,0));
        assertEquals(0,service.list("  ",1,20).total());
        assertEquals("INVALID_STATUS",assertThrows(BusinessException.class, () -> service.list("invalid",1,20)).code());
        verify(repository,never()).list(anyLong(),eq("INVALID"),anyInt(),anyInt());
    }
}
