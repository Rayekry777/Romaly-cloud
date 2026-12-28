package com.roamly.platform.service;

import com.roamly.platform.storage.ObjectStoragePort;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageProbeTest {
    private final ObjectStoragePort store=mock(ObjectStoragePort.class);
    private final StorageInspector inspector=new StorageInspector(null,store);
    private final String id=UUID.randomUUID().toString();
    private final String key="roamly-probes/"+id+".bin";

    @Test void neverDeleteOnMismatchOrUnavailable() {
        when(store.get(key)).thenReturn(new ObjectStoragePort.StoredObject(new byte[]{1},"application/octet-stream"))
            .thenThrow(new IllegalStateException());
        assertEquals("MISMATCH",inspector.probe(id));
        assertEquals("UNVERIFIED",inspector.probe(id));
        verify(store,never()).delete(anyString());
    }

    @Test void cleanupOnlyOwnProbe() {
        when(store.get(key)).thenReturn(new ObjectStoragePort.StoredObject(
            ("roamly-probe:"+id).getBytes(java.nio.charset.StandardCharsets.UTF_8),"application/octet-stream"));
        doThrow(new IllegalStateException()).when(store).delete(key);
        assertEquals("PROBE_RETRY",inspector.probe(id));
        verify(store).delete(key);
        assertThrows(IllegalArgumentException.class,()->inspector.probe("../escaped"));
    }
}
