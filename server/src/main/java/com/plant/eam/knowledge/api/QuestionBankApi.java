package com.plant.eam.knowledge.api;

import java.util.*;

public interface QuestionBankApi {
    record DrawRule(String category, int count) {}

    record Item(UUID id, String kind, String stem, List<String> choices) {}

    record Paper(UUID id, List<Item> questions) {}

    Paper draw(List<DrawRule> rules);

    Paper paper(UUID paperId);

    int score(UUID paperId, Map<UUID, List<String>> answers);
}
