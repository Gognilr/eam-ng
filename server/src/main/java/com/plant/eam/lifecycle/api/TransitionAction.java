package com.plant.eam.lifecycle.api;

@FunctionalInterface
public interface TransitionAction<D> {
    D apply(D document, Object params);
}
