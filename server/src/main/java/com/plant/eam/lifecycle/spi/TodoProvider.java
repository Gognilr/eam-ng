package com.plant.eam.lifecycle.spi;

import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.lifecycle.api.TodoItem;
import java.util.List;

public interface TodoProvider {
    String code();

    int count(CurrentUser user);

    List<TodoItem> list(CurrentUser user, int limit);
}
