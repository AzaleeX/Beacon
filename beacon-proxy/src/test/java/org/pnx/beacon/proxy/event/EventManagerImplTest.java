package org.pnx.beacon.proxy.event;

import org.junit.jupiter.api.Test;
import org.pnx.beacon.api.event.Cancellable;
import org.pnx.beacon.api.event.PostOrder;
import org.pnx.beacon.api.event.Subscribe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventManagerImplTest {

    static final class TestEvent implements Cancellable {
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        boolean cancelled;

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void setCancelled(boolean cancelled) {
            this.cancelled = cancelled;
        }
    }

    public static final class Listener {
        @Subscribe(order = PostOrder.LAST)
        public void last(TestEvent event) {
            event.calls.add("last");
        }

        @Subscribe(order = PostOrder.FIRST)
        public void first(TestEvent event) {
            event.calls.add("first");
            event.setCancelled(true);
        }

        @Subscribe(ignoreCancelled = true)
        public void skippedWhenCancelled(TestEvent event) {
            event.calls.add("skipped");
        }
    }

    @Test
    void handlersRunInOrderAndFailuresAreIsolated() throws Exception {
        EventManagerImpl events = new EventManagerImpl(Executors.newVirtualThreadPerTaskExecutor());
        events.register(null, new Listener());
        events.subscribe(null, TestEvent.class, PostOrder.NORMAL, event -> {
            event.calls.add("throws");
            throw new IllegalStateException("handler bug");
        });
        events.subscribe(null, Object.class, PostOrder.LATE, event -> ((TestEvent) event).calls.add("supertype"));

        TestEvent event = new TestEvent();
        TestEvent result = events.fire(event).get(5, TimeUnit.SECONDS);
        assertSame(event, result);
        assertEquals(List.of("first", "throws", "supertype", "last"), event.calls);
    }

    @Test
    void eventsWithoutHandlersCompleteImmediately() {
        EventManagerImpl events = new EventManagerImpl(command -> {
            throw new AssertionError("must not leave the caller's thread");
        });
        assertTrue(events.fire("nobody listens").isDone());
    }

    @Test
    void aHandlerThatNeverReturnsDoesNotHoldTheCaller() throws Exception {
        EventManagerImpl events = new EventManagerImpl(Executors.newVirtualThreadPerTaskExecutor(), 200);
        java.util.concurrent.CountDownLatch never = new java.util.concurrent.CountDownLatch(1);
        events.subscribe(null, TestEvent.class, PostOrder.NORMAL, event -> {
            try {
                never.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        TestEvent event = new TestEvent();
        long start = System.nanoTime();
        assertSame(event, events.fire(event).get(5, TimeUnit.SECONDS));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3));
        assertTrue(event.isCancelled(), "an unanswered cancellable event must be refused, not let through");
        never.countDown();
    }

    @Test
    void finishedEventsLeaveNoTimerBehind() throws Exception {
        EventManagerImpl events = new EventManagerImpl(Executors.newVirtualThreadPerTaskExecutor(), 60_000);
        events.subscribe(null, TestEvent.class, PostOrder.NORMAL, event -> event.calls.add("seen"));
        int before = EventManagerImpl.pendingTimeouts();
        List<java.util.concurrent.CompletableFuture<TestEvent>> fired = new ArrayList<>();
        for (int i = 0; i < 2_000; i++) {
            fired.add(events.fire(new TestEvent()));
        }
        for (var future : fired) {
            future.get(5, TimeUnit.SECONDS);
        }
        // Each timer is cancelled when its event completes (right after the caller wakes up, so give it a
        // moment); none waits out the minute holding its event.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (EventManagerImpl.pendingTimeouts() > before + 10 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(EventManagerImpl.pendingTimeouts() <= before + 10,
                "timers left: " + (EventManagerImpl.pendingTimeouts() - before));
    }
}
