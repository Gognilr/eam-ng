package com.plant.eam.file.api;

public record FilePayload(byte[] content, String mimeType, String fileName) {}
