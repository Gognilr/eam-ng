package com.plant.eam.notify.api;

public record NotifyStats(long pending, long sent, long failed, long acknowledged) {}
