package com.plant.eam.contractor.infra.access;

import com.plant.eam.contractor.domain.AccessControlAdapter;

@org.springframework.stereotype.Component
class ManualControlAdapter implements AccessControlAdapter {
    public String mode() {
        return "NONE";
    }

    public String pending() {
        return "MANUAL";
    }

    public boolean automatic() {
        return false;
    }
}
