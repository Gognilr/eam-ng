package com.plant.eam.org.api;

import java.util.List;

public interface CertificateTypeApi {
    record Type(String code, String name, int remindDays, boolean attachmentRequired) {}

    List<Type> certificates();
}
