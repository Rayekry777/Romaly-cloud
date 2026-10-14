package com.roamly.verification;

import com.roamly.infrastructure.event.SeataGlobalStatusSource;
import org.apache.seata.tm.api.GlobalTransactionContext;

/** Real TC query used by the finite probe; business services will provide the same service-local binding. */
final class SeataStatusSourceAdapter implements SeataGlobalStatusSource {
    @Override
    public String queryStatusName(String xid) throws Exception {
        return GlobalTransactionContext.reload(xid).getStatus().name();
    }
}
