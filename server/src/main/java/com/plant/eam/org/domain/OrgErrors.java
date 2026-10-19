package com.plant.eam.org.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum OrgErrors implements ErrorCode {
    UNIT_NOT_FOUND("ORG-001", "组织不存在", HttpStatus.NOT_FOUND),
    UNIT_PARENT_INVALID("ORG-002", "上级组织不存在或已停用", HttpStatus.UNPROCESSABLE_ENTITY),
    UNIT_CYCLE("ORG-003", "不能将组织移动到自身或其下级", HttpStatus.CONFLICT),
    UNIT_DISABLE_BLOCKED("ORG-004", "组织仍有在职人员、启用岗位或属地位置，不能停用", HttpStatus.CONFLICT),
    UNIT_USAGE_CHECK_UNAVAILABLE("ORG-005", "组织使用情况检查暂不可用，不能停用组织", HttpStatus.SERVICE_UNAVAILABLE),
    TYPE_NOT_FOUND("ORG-006", "组织类型不存在或已停用", HttpStatus.UNPROCESSABLE_ENTITY),
    TAG_NOT_FOUND("ORG-007", "组织标签不存在或已停用", HttpStatus.UNPROCESSABLE_ENTITY),
    DUTY_NOT_FOUND("ORG-008", "职务不存在或已停用", HttpStatus.UNPROCESSABLE_ENTITY),
    POST_NOT_FOUND("ORG-009", "岗位不存在", HttpStatus.NOT_FOUND),
    PERSON_NOT_FOUND("ORG-010", "人员不存在", HttpStatus.NOT_FOUND),
    PERSON_LEFT("ORG-011", "已离职人员不能执行此操作", HttpStatus.CONFLICT),
    EMPLOYEE_NUMBER_DUPLICATE("ORG-012", "工号已存在", HttpStatus.CONFLICT),
    PRIMARY_POST_CONFLICT("ORG-013", "同一人在该日期范围内只能有一个主岗", HttpStatus.CONFLICT),
    QUALIFICATION_TYPE_NOT_FOUND("ORG-014", "资格类型不存在或已停用", HttpStatus.UNPROCESSABLE_ENTITY),
    QUALIFICATION_NOT_FOUND("ORG-015", "人员资格授权不存在", HttpStatus.NOT_FOUND),
    QUALIFICATION_SCOPE_INVALID("ORG-016", "资格授权范围与资格类型不匹配", HttpStatus.UNPROCESSABLE_ENTITY),
    DATE_RANGE_INVALID("ORG-017", "有效日期范围无效", HttpStatus.UNPROCESSABLE_ENTITY),
    STALE_VERSION("ORG-018", "记录已被其他用户修改，请刷新后重试", HttpStatus.CONFLICT),
    CODE_DUPLICATE("ORG-019", "编码已存在", HttpStatus.CONFLICT),
    REQUIRED_ATTACHMENT_MISSING("ORG-020", "此资格类型要求提供授权文件或证书", HttpStatus.UNPROCESSABLE_ENTITY),
    ACTIVE_CHILD_EXISTS("ORG-021", "组织仍有启用的下级组织，不能停用", HttpStatus.CONFLICT),
    SENSITIVE_DATA_KEY_UNAVAILABLE("ORG-022", "敏感字段加密密钥不可用", HttpStatus.SERVICE_UNAVAILABLE),
    UNIT_NAME_CONFLICT("ORG-023", "同一上级组织下已存在同名组织", HttpStatus.CONFLICT),
    UNIT_PATH_TOO_LONG("ORG-024", "组织层级过深，无法生成组织路径", HttpStatus.UNPROCESSABLE_ENTITY),
    TAG_UNIQUE_CONFLICT("ORG-025", "该组织标签已绑定到其他组织", HttpStatus.CONFLICT),
    INVALID_TAG_LIST("ORG-026", "组织标签列表无效", HttpStatus.UNPROCESSABLE_ENTITY),
    TYPE_IN_USE("ORG-027", "组织类型仍被组织节点使用，不能停用或改编码", HttpStatus.CONFLICT),
    TAG_IN_USE("ORG-028", "组织标签仍被组织节点使用，不能改编码", HttpStatus.CONFLICT),
    DUTY_IN_USE("ORG-029", "职务仍被岗位使用，不能改编码", HttpStatus.CONFLICT),
    INVALID_PERSON_TYPE("ORG-030", "人员类型无效", HttpStatus.UNPROCESSABLE_ENTITY),
    PERSON_POST_NOT_FOUND("ORG-031", "人员任职记录不存在", HttpStatus.NOT_FOUND),
    QUAL_ATTACHMENT_UNAVAILABLE("ORG-032", "资格附件服务暂不可用", HttpStatus.SERVICE_UNAVAILABLE),
    QUAL_LOCATION_CHECK_UNAVAILABLE("ORG-033", "资格授权装置校验暂不可用", HttpStatus.SERVICE_UNAVAILABLE),
    QUAL_TYPE_IN_USE("ORG-034", "资格类型仍有授权记录，不能改编码", HttpStatus.CONFLICT),
    QUALIFICATION_ALREADY_REVOKED("ORG-035", "人员资格授权已撤销", HttpStatus.CONFLICT),
    PERSON_ATTACHMENT_UNAVAILABLE("ORG-036", "人员附件服务暂不可用", HttpStatus.SERVICE_UNAVAILABLE),
    UNIT_REFERENCE_DISABLED("ORG-037", "组织已停用，不能新增引用", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;

    OrgErrors(String code, String message, HttpStatus status) {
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
