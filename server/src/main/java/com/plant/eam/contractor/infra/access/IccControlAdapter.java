package com.plant.eam.contractor.infra.access;

import com.plant.eam.contractor.domain.AccessControlAdapter;

@org.springframework.stereotype.Component
class IccControlAdapter implements AccessControlAdapter {
    public String mode() {
        return "ICC_API";
    }

    public String pending() {
        return "PENDING";
    }

    public boolean automatic() {
        return true;
    }
}
