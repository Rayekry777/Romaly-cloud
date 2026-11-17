package com.roamly.infrastructure.event;

/** Reads one global transaction status from the configured Seata transaction coordinator. */
@FunctionalInterface
public interface SeataGlobalStatusSource {
    String queryStatusName(String xid) throws Exception;
}
