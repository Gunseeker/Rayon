package dev.lazurite.rayon.api.event;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** A callback list that invokes listeners in registration order on the dispatching thread. */
public final class PhysicsEvent<T> {
    private final List<T> listeners = new CopyOnWriteArrayList<>();

    public void register(T listener) {
        listeners.add(listener);
    }

    public boolean hasListeners() {
        return !listeners.isEmpty();
    }

    public void dispatch(Consumer<T> callback) {
        listeners.forEach(callback);
    }
}

