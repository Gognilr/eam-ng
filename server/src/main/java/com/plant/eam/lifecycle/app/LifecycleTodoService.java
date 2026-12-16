package com.plant.eam.lifecycle.app;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.lifecycle.api.TodoItem;
import com.plant.eam.lifecycle.domain.LifecycleErrors;
import com.plant.eam.lifecycle.spi.LiveTodoProvider;
import com.plant.eam.lifecycle.spi.TodoProvider;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LifecycleTodoService {

    private final CurrentUserApi currentUserApi;
    private final List<TodoProvider> providers;

    private record CountKey(UUID userId, String code) {}

    private final Cache<CountKey, Integer> countCache =
            Caffeine.newBuilder().expireAfterWrite(Duration.ofMinutes(1)).build();

    public LifecycleTodoService(CurrentUserApi currentUserApi, List<TodoProvider> providers) {
        this.currentUserApi = currentUserApi;
        this.providers =
                providers.stream().sorted(Comparator.comparing(TodoProvider::code)).toList();
        this.providers.stream()
                .collect(
                        Collectors.toMap(
                                TodoProvider::code,
                                Function.identity(),
                                (left, right) -> {
                                    throw new IllegalStateException("待办提供者编码重复");
                                }));
    }

    @Transactional(readOnly = true)
    public List<TodoItem> list(int limit) {
        if (limit < 0) throw new BizException(LifecycleErrors.TODO_LIMIT_INVALID);
        if (limit == 0) return List.of();
        CurrentUser user = currentUserApi.current();
        List<TodoItem> items = new ArrayList<>();
        for (TodoProvider provider : providers) {
            List<TodoItem> provided = provider.list(user, limit);
            if (provided == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
            for (TodoItem item : provided) {
                if (item == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
                if (items.size() == limit) return List.copyOf(items);
                items.add(item);
            }
        }
        return List.copyOf(items);
    }

    @Transactional(readOnly = true)
    public Map<String, Integer> counts() {
        CurrentUser user = currentUserApi.current();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (TodoProvider provider : providers) {
            int count =
                    provider instanceof LiveTodoProvider
                            ? checkedCount(provider, user)
                            : countCache.get(
                                    new CountKey(user.id(), provider.code()),
                                    ignored -> checkedCount(provider, user));
            counts.put(provider.code(), count);
        }
        return Collections.unmodifiableMap(counts);
    }

    private int checkedCount(TodoProvider provider, CurrentUser user) {
        int count = provider.count(user);
        if (count < 0) throw new BizException(CommonErrors.INTERNAL_ERROR);
        return count;
    }
}
