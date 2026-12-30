package com.plant.eam.project.spi;

import java.time.*;
import java.util.*;

/** 移交模块就指定项目和分项核对真实移交版本，不接受页面确认。 */
public interface HandoverProof {
    boolean verified(UUID project, UUID item, UUID order, UUID completion);
}
