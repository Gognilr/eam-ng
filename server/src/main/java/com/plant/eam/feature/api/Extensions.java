package com.plant.eam.feature.api;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/** Resolves the active implementation for a module-owned extension point. */
public final class Extensions {

    private static final AtomicReference<Function<Class<?>, ?>> RESOLVER = new AtomicReference<>();

    private Extensions() {}

    public static <T> T get(Class<T> extensionPoint) {
        Objects.requireNonNull(extensionPoint, "extensionPoint");
        Function<Class<?>, ?> resolver = RESOLVER.get();
        if (resolver == null) {
            throw new IllegalStateException("模块扩展目录尚未初始化");
        }
        Object implementation = resolver.apply(extensionPoint);
        if (!extensionPoint.isInstance(implementation)) {
            throw new IllegalStateException("扩展点没有可用实现：" + extensionPoint.getName());
        }
        return extensionPoint.cast(implementation);
    }

    public static void bind(Function<Class<?>, ?> resolver) {
        RESOLVER.set(Objects.requireNonNull(resolver, "resolver"));
    }
}
