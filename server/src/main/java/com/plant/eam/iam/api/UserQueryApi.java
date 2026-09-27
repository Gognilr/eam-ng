package com.plant.eam.iam.api;

import java.util.Optional;
import java.util.UUID;

public interface UserQueryApi {
    Optional<UserRef> user(UUID userId);

    Optional<UserRef> userOfPerson(UUID personId);
}
