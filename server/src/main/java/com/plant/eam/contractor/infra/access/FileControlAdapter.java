package com.plant.eam.contractor.infra.access;

import com.plant.eam.contractor.domain.AccessControlAdapter;

@org.springframework.stereotype.Component
class FileControlAdapter implements AccessControlAdapter {
    public String mode() {
        return "FILE";
    }

    public String pending() {
        return "EXPORT_PENDING";
    }

    public boolean automatic() {
        return false;
    }
}
