package com.plant.eam.notify.api;

import java.util.List;

public record NotifyPreference(String category, List<String> channels) {
    public NotifyPreference {
        channels = channels == null ? List.of() : List.copyOf(channels);
    }
}
