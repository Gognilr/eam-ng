package com.plant.eam.lifecycle.api;

public record GuardResult(boolean allowed, String reason) {

    public static GuardResult allow() {
        return new GuardResult(true, null);
    }

    public static GuardResult reject(String reason) {
        return new GuardResult(false, reason);
    }
}
