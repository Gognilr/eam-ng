package com.plant.eam.attr.spi;

public interface AttrAuditPort {
    void log(AttrAuditEntry entry);
}
