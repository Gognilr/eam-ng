package com.plant.eam.iam.app;

import com.plant.eam.audit.spi.SignatureIdentityPort;
import com.plant.eam.iam.api.CredentialVerificationApi;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.org.api.OrgQueryApi;
import org.springframework.stereotype.Component;

@Component
class SignatureIdentityAdapter implements SignatureIdentityPort {
    private final CurrentUserApi users;
    private final CredentialVerificationApi credentials;
    private final OrgQueryApi people;

    SignatureIdentityAdapter(
            CurrentUserApi users, CredentialVerificationApi credentials, OrgQueryApi people) {
        this.users = users;
        this.credentials = credentials;
        this.people = people;
    }

    public Actor current() {
        var user = users.current();
        return new Actor(
                user.id(),
                user.personId(),
                user.personId() == null ? user.username() : people.person(user.personId()).name());
    }

    public boolean verifyPassword(String credential) {
        return credential != null && credentials.verifyCurrentPassword(credential);
    }
}
