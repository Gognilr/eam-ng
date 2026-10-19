package com.plant.eam.demo.api;

import java.util.List;

public record DemoRequestPage(List<DemoRequestRow> items, long total, int page, int size) {}
