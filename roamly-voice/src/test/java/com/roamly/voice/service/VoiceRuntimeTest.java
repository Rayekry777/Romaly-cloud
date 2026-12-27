package com.roamly.voice.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.voice.service.AssistantLease;
import com.roamly.voice.service.agent.*;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;

/** 无数据库和网络，覆盖首次加载、回滚、失联和旧任务复用。 */
class VoiceRuntimeTest {
    private final VoiceRuntimeSource snapshots = mock(VoiceRuntimeSource.class);
    private final AssistantLease lease = mock(AssistantLease.class);
    private final IntentModel model = mock(IntentModel.class);
    private VoiceRuntime runtime;

    static VoiceRuntime runtime(VoiceRuntimeSource source, AssistantLease lease, IntentModel model) {
        var factory = new StaticListableBeanFactory();
        factory.addBean("snapshots", source);
        factory.addBean("lease", lease);
        factory.addBean("model", model);
        factory.addBean("meters", new SimpleMeterRegistry());
        return new VoiceRuntime(factory.getBeanProvider(VoiceRuntimeSource.class),
                factory.getBeanProvider(IntentModel.class), lease, factory.getBeanProvider(MeterRegistry.class));
    }

    @BeforeEach
    void create() {
        runtime = runtime(snapshots, lease, model);
        when(model.mayRenew()).thenReturn(true);
    }

    @AfterEach
    void stop() { runtime.stop(); }

    @Test
    void lostNotificationAndRollbackCannotReviveBoundWork() {
        var one = PolicyFixture.snapshot(1);
        var two = PolicyFixture.snapshot(2);
        when(snapshots.current()).thenReturn(one, one, two, one, two);
        runtime.poll();
        AgentPolicy original = runtime.current();
        assertEquals(1, original.revision());
        verify(snapshots).acknowledge(1, one.checksum(), true, "APPLIED");
        verify(lease).renew(original.stamp(), true);
        runtime.poll();
        assertSame(original, runtime.current());
        try (var scope = runtime.bind(original)) {
            runtime.poll();
            assertSame(AgentPolicy.BASIC, runtime.policy());
            assertEquals(2, runtime.current().revision());
        }
        runtime.poll();
        assertEquals(2, runtime.current().revision());
        runtime.poll();
        assertEquals(2, runtime.current().revision());
        assertNotEquals(original.stamp(), runtime.current().stamp());
        verify(lease, times(2)).offline();
    }

    @Test
    void ongoingTurnKeepsPromptAndTemperatureUntilPermissionChange() {
        var original = PolicyFixture.snapshot(10);
        var edited = PolicyFixture.snapshot(11, original.configJson()
                .replace("本地向导", "西安导游").replace("0.2", "0.7"));
        var presentation = new VoiceRuntimeSource.Snapshot(11, 10, edited.checksum(), edited.configJson(), true);
        var restricted = PolicyFixture.snapshot(12, edited.configJson().replace("\"actionsEnabled\":true",
                "\"actionsEnabled\":false"));
        when(snapshots.current()).thenReturn(original, presentation, restricted);
        runtime.poll();
        var pinned = runtime.current();
        runtime.modelResult(true);
        try (var scope = runtime.bind(pinned)) {
            runtime.poll();
            assertSame(pinned, runtime.policy());
            assertEquals(0.2, runtime.policy().config().inference().temperature());
            assertEquals("西安导游", runtime.current().config().prompts().persona());
            assertEquals(0.7, runtime.current().config().inference().temperature());
            assertEquals(1.0, runtime.metrics.get("roamly.voice.model.status").gauge().value());
            verify(lease, times(2)).renew(pinned.stamp(), true);
            verify(lease).offline();
            runtime.poll();
            assertSame(AgentPolicy.BASIC, runtime.policy());
            assertFalse(runtime.current().permits("previewPurchase"));
            verify(lease, times(2)).offline();
            verify(lease).renew(runtime.current().stamp(), false);
        }
    }

    @Test
    void expiredOrUnavailableSnapshotStopsTransactionsAndDoesNotFabricateHealth() {
        var current = PolicyFixture.snapshot(7);
        when(snapshots.current()).thenReturn(current).thenThrow(new IllegalStateException("offline"));
        runtime.poll();
        var status = runtime.metrics.get("roamly.voice.model.status").gauge();
        assertEquals(-1.0, status.value());
        runtime.modelResult(true);
        assertEquals(1.0, status.value());
        ReflectionTestUtils.setField(runtime, "freshUntil", System.nanoTime()-1);
        assertSame(AgentPolicy.BASIC, runtime.current());
        assertEquals(0.0, status.value());
        runtime.poll();
        assertSame(AgentPolicy.BASIC, runtime.policy());
        verify(lease, atLeast(2)).offline();
    }

    @Test
    void badDigestOrForbiddenParameterNeverGoesLive() {
        var s = PolicyFixture.snapshot(2);
        var tamper = new VoiceRuntimeSource.Snapshot(2, 2, s.checksum(), s.configJson() + " ", true);
        when(snapshots.current()).thenReturn(tamper, PolicyFixture.snapshot(3,
                s.configJson().replace(AgentPolicy.MODEL, "unsupported-alias")));
        runtime.poll();
        assertSame(AgentPolicy.BASIC, runtime.current());
        runtime.poll();
        assertSame(AgentPolicy.BASIC, runtime.current());
        verify(lease, never()).renew(anyString(), eq(true));
    }
}
