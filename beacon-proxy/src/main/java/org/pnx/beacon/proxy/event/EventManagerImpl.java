package org.pnx.beacon.proxy.event;

import org.pnx.beacon.api.event.Cancellable;
import org.pnx.beacon.api.event.EventManager;
import org.pnx.beacon.api.event.PostOrder;
import org.pnx.beacon.api.event.Subscribe;
import org.pnx.beacon.api.plugin.BeaconPlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Event bus. Handlers of one event run one after the other, in {@link PostOrder}, on a virtual thread;
 * an event nobody listens to completes immediately without leaving the caller's thread.
 */
public final class EventManagerImpl implements EventManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(EventManagerImpl.class);

    private record Handler(BeaconPlugin plugin, Class<?> type, PostOrder order, boolean ignoreCancelled,
                           Consumer<Object> action, String description, long sequence) {
    }

    private final List<Handler> handlers = new CopyOnWriteArrayList<>();
    private final Map<Class<?>, List<Handler>> cache = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private final Executor executor;
    /** How long an event may wait for its handlers before the caller goes on without them. */
    private final long timeoutMillis;
    /** A handler slower than this is reported, so a plugin blocking the event bus is easy to find. */
    private static final long SLOW_HANDLER_NANOS = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(500);
    static final long DEFAULT_TIMEOUT_MILLIS = 10_000;
    /**
     * Arms the event timeouts. Each one is cancelled, and dropped from the queue, as soon as its event
     * completes: a busy network fires many events, and a timer left behind would hold each event for the
     * whole timeout.
     */
    private static final java.util.concurrent.ScheduledThreadPoolExecutor TIMEOUTS = timeouts();

    public EventManagerImpl(Executor executor) {
        this(executor, DEFAULT_TIMEOUT_MILLIS);
    }

    EventManagerImpl(Executor executor, long timeoutMillis) {
        this.executor = Objects.requireNonNull(executor);
        this.timeoutMillis = timeoutMillis;
    }

    @Override
    public void register(BeaconPlugin plugin, Object listener) {
        Objects.requireNonNull(listener, "listener");
        int registered = 0;
        for (Method method : listener.getClass().getMethods()) {
            Subscribe subscribe = method.getAnnotation(Subscribe.class);
            if (subscribe == null) {
                continue;
            }
            if (method.getParameterCount() != 1 || Modifier.isStatic(method.getModifiers())) {
                throw new IllegalArgumentException("@Subscribe method " + method + " must be an instance method "
                        + "taking exactly one event parameter");
            }
            method.setAccessible(true);
            Class<?> type = method.getParameterTypes()[0];
            add(plugin, type, subscribe.order(), subscribe.ignoreCancelled(), event -> invoke(method, listener, event),
                    listener.getClass().getName() + "#" + method.getName());
            registered++;
        }
        if (registered == 0) {
            LOGGER.warn("{} has no @Subscribe methods", listener.getClass().getName());
        }
    }

    private static void invoke(Method method, Object listener, Object event) {
        try {
            method.invoke(listener, event);
        } catch (InvocationTargetException e) {
            throw new HandlerException(e.getCause());
        } catch (IllegalAccessException e) {
            throw new HandlerException(e);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <E> void subscribe(BeaconPlugin plugin, Class<E> eventType, PostOrder order, Consumer<? super E> handler) {
        Objects.requireNonNull(handler, "handler");
        add(plugin, eventType, order, false, event -> ((Consumer<Object>) handler).accept(event),
                handler.getClass().getName());
    }

    private void add(BeaconPlugin plugin, Class<?> type, PostOrder order, boolean ignoreCancelled,
                     Consumer<Object> action, String description) {
        handlers.add(new Handler(plugin, Objects.requireNonNull(type), Objects.requireNonNull(order),
                ignoreCancelled, action, description, sequence.incrementAndGet()));
        cache.clear();
    }

    @Override
    public void unregisterAll(BeaconPlugin plugin) {
        handlers.removeIf(handler -> handler.plugin() == plugin);
        cache.clear();
    }

    @Override
    public <E> CompletableFuture<E> fire(E event) {
        Objects.requireNonNull(event, "event");
        List<Handler> matching = cache.computeIfAbsent(event.getClass(), this::resolve);
        if (matching.isEmpty()) {
            return CompletableFuture.completedFuture(event);
        }
        java.util.concurrent.atomic.AtomicReference<Handler> running = new java.util.concurrent.atomic.AtomicReference<>();
        CompletableFuture<E> done = CompletableFuture.supplyAsync(() -> {
            dispatch(event, matching, running);
            return event;
        }, executor);
        // A handler that never returns (a plugin waiting on the network) must not freeze the player or the
        // server switch waiting for the event: past the timeout the caller goes on, with a cancellable
        // event cancelled.
        CompletableFuture<E> result = new CompletableFuture<>();
        done.whenComplete((value, error) -> {
            if (error != null) {
                result.completeExceptionally(error);
            } else {
                result.complete(value);
            }
        });
        Runnable expire = () -> {
            if (result.isDone()) {
                return;
            }
            // Fail closed: a cancellable event may be a plugin's check (a ban, a whitelist on login, a
            // filter on chat) that never answered. Going on with it would let through what it might refuse.
            boolean refused = event instanceof Cancellable cancellable && !cancellable.isCancelled();
            if (refused) {
                ((Cancellable) event).setCancelled(true);
            }
            if (result.complete(event)) {
                Handler late = running.get();
                LOGGER.warn("{} took more than {} ms in {} of {}; Beacon went on without waiting for it{}",
                        event.getClass().getSimpleName(), timeoutMillis,
                        late == null ? "a handler" : late.description(),
                        late == null || late.plugin() == null ? "Beacon" : late.plugin().getDescription().id(),
                        refused ? " and refused it" : "");
            }
        };
        // The timer thread only hands the expiry over: what waits on the event then runs on the executor.
        java.util.concurrent.ScheduledFuture<?> timeout = TIMEOUTS.schedule(() -> executor.execute(expire),
                timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
        result.whenComplete((value, error) -> timeout.cancel(false));
        return result;
    }

    /** Pending event timeouts, for tests. */
    static int pendingTimeouts() {
        return TIMEOUTS.getQueue().size();
    }

    private static java.util.concurrent.ScheduledThreadPoolExecutor timeouts() {
        java.util.concurrent.ScheduledThreadPoolExecutor executor = new java.util.concurrent.ScheduledThreadPoolExecutor(1,
                runnable -> {
                    Thread thread = new Thread(runnable, "beacon-event-timeouts");
                    thread.setDaemon(true);
                    return thread;
                });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    private List<Handler> resolve(Class<?> eventClass) {
        List<Handler> matching = new ArrayList<>();
        for (Handler handler : handlers) {
            if (handler.type().isAssignableFrom(eventClass)) {
                matching.add(handler);
            }
        }
        matching.sort(Comparator.comparing(Handler::order).thenComparingLong(Handler::sequence));
        return List.copyOf(matching);
    }

    private static void dispatch(Object event, List<Handler> matching,
                                 java.util.concurrent.atomic.AtomicReference<Handler> running) {
        for (Handler handler : matching) {
            if (handler.ignoreCancelled() && event instanceof Cancellable cancellable && cancellable.isCancelled()) {
                continue;
            }
            running.set(handler);
            long start = System.nanoTime();
            try {
                handler.action().accept(event);
                long took = System.nanoTime() - start;
                if (took > SLOW_HANDLER_NANOS) {
                    LOGGER.warn("Event handler {} of {} took {} ms on {}: move slow work off the event", handler.description(),
                            handler.plugin() == null ? "Beacon" : handler.plugin().getDescription().id(),
                            took / 1_000_000, event.getClass().getSimpleName());
                }
            } catch (Throwable t) {
                Throwable cause = t instanceof HandlerException && t.getCause() != null ? t.getCause() : t;
                String owner = handler.plugin() == null ? "Beacon" : handler.plugin().getDescription().id();
                LOGGER.error("Event handler {} of {} failed on {}", handler.description(), owner,
                        event.getClass().getSimpleName(), cause);
            }
        }
    }

    private static final class HandlerException extends RuntimeException {
        HandlerException(Throwable cause) {
            super(cause);
        }
    }
}
