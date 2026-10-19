package com.plant.eam.lifecycle.api;

public record DocSummary(
        String docNo,
        String title,
        String status,
        String equipmentName,
        String organizationName,
        String route) {}
