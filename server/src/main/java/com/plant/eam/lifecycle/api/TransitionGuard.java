package com.plant.eam.lifecycle.api;

@FunctionalInterface
public interface TransitionGuard<D> {
    GuardResult check(D document);
}
