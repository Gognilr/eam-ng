package com.plant.eam.knowledge.api;

import java.util.UUID;
import java.time.LocalDate;

public interface ReadCampaignApi {
    record Audience(boolean everyone,UUID orgId,UUID postId,String specialty,UUID roleId) {}
    record Start(String sourceType,UUID sourceId,Audience audience,LocalDate due,boolean mandatory) {}
    UUID start(Start command);
}
