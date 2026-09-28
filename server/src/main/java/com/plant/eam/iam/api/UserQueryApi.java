package com.plant.eam.iam.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserQueryApi {
    List<UserOptionRef> activeUserOptions();

    List<UserRef> activeUsers();

    Optional<UserRef> user(UUID userId);

    Optional<UserRef> userOfPerson(UUID personId);
}
