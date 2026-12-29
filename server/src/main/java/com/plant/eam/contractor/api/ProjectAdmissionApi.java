package com.plant.eam.contractor.api;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

public interface ProjectAdmissionApi {
    record Company(UUID id,String name,boolean admitted,boolean suspended){}
    @io.swagger.v3.oas.annotations.media.Schema(name="ProjectIdentity")
    record Identity(UUID pass,int version,UUID person,String name,String photo,UUID entry,UUID company,UUID location){}
    record Machine(UUID pass,UUID line,String name,String serial,BigDecimal received,BigDecimal remaining){}
    boolean visible(UUID company);
    Company company(UUID id);
    Identity inspect(String code,UUID company,UUID location);
    UUID sign(String code,UUID pass,int version,UUID person,UUID company,UUID location,UUID project,UUID image,UUID ink);
    Machine machine(UUID pass,UUID line,UUID company);
    boolean eligible(UUID person,UUID company,UUID location);
}
