package com.tandoorhouse.dashboard.analytics;

import com.tandoorhouse.dashboard.events.EventBus;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Memoises dashboard aggregates (they are expensive over 130,000 orders and the same pages are requested repeatedly).
 * Any change to the data (an import or a live POS delivery) calls {@link #changed}, which empties the cache and tells open dashboards.
 */
@Component
public class Cache {
    private static final int MAX = 600;
    private final Map<String, Object> store = new ConcurrentHashMap<>();
    private final AtomicLong version = new AtomicLong(1);
    private final EventBus bus;
    public Cache(EventBus bus) { this.bus = bus; }

    @SuppressWarnings("unchecked")
    public <T> T get(String key, Supplier<T> loader) {
        Object v = store.get(key);
        if (v != null) return (T) v;
        T t = loader.get();
        if (store.size() > MAX) store.clear();
        store.put(key, t);
        return t;
    }
    public long version() { return version.get(); }
    public void changed(String reason) { store.clear(); bus.publish("data-changed", Map.of("version", version.incrementAndGet(), "reason", reason)); }
}
