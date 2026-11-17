package com.roamly.trade.client;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.matches;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.roamly.clients.product.ProductTradeClient;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ProductGlobalOutcomeGatewayTest {
    private final ProductTradeClient products = mock(ProductTradeClient.class);
    private final ProductGlobalOutcomeGateway gateway = new ProductGlobalOutcomeGateway(products);

    @AfterEach
    void clearXid() {
        if (RootContext.getXID() != null) RootContext.unbind();
    }

    @Test
    void signsIdempotentConfirmationOnlyAfterGlobalTransactionReturns() {
        gateway.markCommitted("seata-xid-91");

        verify(products).confirmGlobalCommit(
                matches("product-global-commit-[a-f0-9]{64}"),
                matches("[0-9a-f-]{36}"),
                matches("00-[a-f0-9]{32}-[a-f0-9]{16}-0[01]"),
                argThat(command -> "seata-xid-91".equals(command.xid())));
    }

    @Test
    void refusesToConfirmWhileTheGlobalXidIsStillBound() {
        RootContext.bind("seata-xid-91");

        assertThrows(IllegalStateException.class, () -> gateway.markCommitted("seata-xid-91"));
        verifyNoInteractions(products);
    }
}
