package com.plant.eam.asset.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class EquipmentHandover implements EquipmentHandoverApi {
    private final EquipmentCreationService creation;
    private final EquipmentChangeApplyService change;
    private final DataScopeChecker scope;
    private final PermissionApi rights;
    private final CurrentUserApi current;
    private final jakarta.validation.Validator validator;
    private final ObjectMapper json;

    public EquipmentHandover(
            EquipmentCreationService creation,
            EquipmentChangeApplyService change,
            DataScopeChecker scope,
            PermissionApi rights,
            CurrentUserApi current,
            jakarta.validation.Validator validator,
            ObjectMapper json) {
        this.creation = creation;
        this.change = change;
        this.scope = scope;
        this.rights = rights;
        this.current = current;
        this.validator = validator;
        this.json = json;
    }

    private void require(UUID project, String action) {
        var actor = current.current();
        scope.requireWrite("PROJECT", project);
        if (actor.deviceId() != null
                || !rights.has(actor.id(), "project:handover:manage")
                || !rights.has(actor.id(), action))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private void check(UUID project, EquipmentCreateRequest input) {
        require(project, "asset:equipment:edit");
        if (input == null || input.getLocationId() == null || !validator.validate(input).isEmpty())
            throw new BizException(CommonErrors.BAD_REQUEST);
        scope.requireRead("ASSET_LOCATION", input.getLocationId());
    }

    public UUID submitReview(UUID project, EquipmentCreateRequest input) {
        check(project, input);
        return creation.submitCreate(input);
    }

    public EquipmentCreatedRef createFromHandover(UUID project, EquipmentCreateRequest input) {
        check(project, input);
        return creation.create(input);
    }

    public UUID requestScrap(UUID project, UUID equipment, String reason) {
        require(project, "asset:change:apply");
        scope.requireWrite("EQUIPMENT", equipment);
        var draft = new EquipmentChangeCreateRequest();
        draft.setChangeType("SCRAP");
        draft.setEquipmentId(equipment);
        draft.setReason(reason);
        var request = change.create(draft);
        var submit = new EquipmentChangeActionRequest();
        submit.setVersion(json.valueToTree(request.version()));
        return change.submit(request.id(), submit).id();
    }
}
