package com.plant.eam.org.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Qualification validity queries shared with approval and business modules. */
public interface QualificationApi {

    boolean isValid(UUID personId, String qualTypeCode, LocalDate onDate, UUID locationIdOrNull);

    List<PersonRef> qualifiedPersons(String qualTypeCode, UUID locationIdOrNull, LocalDate onDate);

    boolean isValid(
            UUID personId,
            String qualTypeCode,
            LocalDate onDate,
            UUID locationIdOrNull,
            String specialtyCodeOrNull);

    List<PersonRef> qualifiedPersons(
            String qualTypeCode,
            UUID locationIdOrNull,
            LocalDate onDate,
            String specialtyCodeOrNull);
}
