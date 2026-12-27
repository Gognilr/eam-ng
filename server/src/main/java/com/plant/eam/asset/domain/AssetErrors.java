package com.plant.eam.asset.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum AssetErrors implements ErrorCode {
    LOCATION_TREE_INVALID("ASSET-001", "位置树包含重复节点、缺失上级或循环关系", HttpStatus.CONFLICT),
    LOCATION_PATH_TOO_LONG("ASSET-002", "位置层级过深，无法生成位置路径", HttpStatus.UNPROCESSABLE_ENTITY),
    LOCATION_TAG_INVALID(
            "ASSET-003", "位号必须为大写字母、数字或短横线，长度不超过50字符", HttpStatus.UNPROCESSABLE_ENTITY),
    LOCATION_TAG_SOURCE_INVALID("ASSET-004", "位号来源无效或补编依据缺失", HttpStatus.UNPROCESSABLE_ENTITY),
    LOCATION_DUPLICATE("ASSET-005", "内部编码或启用位号重复", HttpStatus.CONFLICT),
    LOCATION_ACTION_INVALID("ASSET-006", "当前状态或位置关联不允许此动作", HttpStatus.CONFLICT),
    LOCATION_USAGE_UNAVAILABLE("ASSET-007", "缺少可信占用检查或位置仍被使用，不能停用", HttpStatus.CONFLICT),
    CLASSIFICATION_TREE_INVALID("ASSET-008", "分类树包含重复节点、缺失上级或循环关系", HttpStatus.CONFLICT),
    CLASSIFICATION_INPUT_INVALID(
            "ASSET-009", "分类层级、资产域或继承专业不符合约定", HttpStatus.UNPROCESSABLE_ENTITY),
    CLASS_PART_DUPLICATE("ASSET-010", "所属分类中的部位编码重复", HttpStatus.CONFLICT),
    CLASS_PART_ACTION_INVALID("ASSET-011", "部位或所属分类当前状态不允许此动作", HttpStatus.CONFLICT),
    CLASSIFICATION_ACTION_INVALID("ASSET-012", "分类或祖先当前状态不允许此动作", HttpStatus.CONFLICT),
    MANUFACTURER_DUPLICATE("ASSET-013", "制造商名称重复，停用名称仍保留", HttpStatus.CONFLICT),
    MANUFACTURER_ACTION_INVALID("ASSET-014", "制造商当前状态不允许此动作", HttpStatus.CONFLICT),
    MODEL_DUPLICATE("ASSET-015", "制造商中的型号编号重复，停用型号仍保留", HttpStatus.CONFLICT),
    MODEL_PARAMETERS_INVALID("ASSET-016", "型号参数不符合当前适用模板", HttpStatus.UNPROCESSABLE_ENTITY),
    MODEL_ACTION_INVALID("ASSET-017", "型号当前状态不允许此动作", HttpStatus.CONFLICT),
    CLASSIFICATION_POLICY_INVALID(
            "ASSET-018", "分类默认特种设备种类必须引用种类根项", HttpStatus.UNPROCESSABLE_ENTITY),
    EQUIPMENT_REFERENCE_INVALID("ASSET-019", "设备当前状态不允许新引用", HttpStatus.CONFLICT),
    EQUIPMENT_EVENT_ACTION_INVALID("ASSET-020", "履历记录当前状态不允许此动作", HttpStatus.CONFLICT),
    EQUIPMENT_STATUS_ACTION_INVALID("ASSET-021", "当前状态不允许手工调整或目标状态与当前相同", HttpStatus.CONFLICT),
    EQUIPMENT_MODEL_MISMATCH("ASSET-022", "设备的型号、制造商和子类与所选型号不一致", HttpStatus.UNPROCESSABLE_ENTITY),
    EQUIPMENT_PARAMETERS_INVALID("ASSET-023", "设备参数不符合当前适用模板", HttpStatus.UNPROCESSABLE_ENTITY),
    EQUIPMENT_DUPLICATE("ASSET-024", "制造商和型号范围内的出厂编号已存在", HttpStatus.CONFLICT),
    EQUIPMENT_CREATION_CONFLICT("ASSET-025", "设备编码、初始安装位置或制造商型号内出厂编号冲突", HttpStatus.CONFLICT),
    SPECIAL_REGISTRATION_DATE_INVALID(
            "ASSET-026", "特种设备检验周期或下次日期不符合约定", HttpStatus.UNPROCESSABLE_ENTITY),
    SPECIAL_REGISTRATION_FLAG_REQUIRED("ASSET-027", "当前设备未标记为特种设备，不能维护登记", HttpStatus.CONFLICT),
    SPECIAL_REGISTRATION_TEMPLATE_UNAVAILABLE("ASSET-028", "登记模板已配置但无可用发布版本", HttpStatus.CONFLICT),
    EQUIPMENT_CHANGE_ACTION_INVALID("ASSET-029", "变动申请当前状态不允许此动作", HttpStatus.CONFLICT),
    EQUIPMENT_CHANGE_SCRAP_STATUS_UNAVAILABLE(
            "ASSET-030", "报废恢复处理尚未配置完整，暂不能提交，请联系管理员", HttpStatus.CONFLICT),
    EQUIPMENT_REVIEW_REQUIRED("ASSET-032", "请先送设备组核对，确认后按原内容办理", HttpStatus.CONFLICT),
    EQUIPMENT_CHANGE_FLOW_UNAVAILABLE("ASSET-031", "变动申请未能选定审批流，无法提交", HttpStatus.CONFLICT),
    RUN_STOP_CONFIRMATION_REQUIRED(
            "ASSET-033", "上次启动尚未停止，请核对两次启动之间的停止时刻并确认补记", HttpStatus.CONFLICT),
    RUN_SEQUENCE_INVALID(
            "ASSET-034", "启停时刻或顺序不一致，请核对原记录和作废原因", HttpStatus.CONFLICT),
    RUN_ACTION_INVALID("ASSET-035", "当前设备状态或禁用标记不允许此启停动作", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;

    AssetErrors(String code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }

    @Override
    public HttpStatus status() {
        return status;
    }
}
