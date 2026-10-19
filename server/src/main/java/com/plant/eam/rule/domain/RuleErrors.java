package com.plant.eam.rule.domain;

import com.plant.eam.common.ErrorCode;
import org.springframework.http.HttpStatus;

public enum RuleErrors implements ErrorCode {
    VERSION_UNAVAILABLE("RULE-001", "规则集或版本不可用：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    NO_RULE_MATCHED("RULE-002", "没有规则行命中：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    EVALUATION_DATA_INVALID("RULE-003", "规则配置或求值结果处理失败", HttpStatus.INTERNAL_SERVER_ERROR),
    CONDITION_INVALID("RULE-004", "规则条件无效：{0}", HttpStatus.UNPROCESSABLE_ENTITY),
    PREDICATE_UNAVAILABLE("RULE-005", "规则关系运算没有可用的模块解析器", HttpStatus.UNPROCESSABLE_ENTITY),
    RULE_SET_NOT_FOUND("RULE-006", "规则集或版本不存在", HttpStatus.NOT_FOUND),
    DRAFT_IMMUTABLE("RULE-007", "只有草稿版本可以修改或发布", HttpStatus.CONFLICT),
    SIMULATION_NOT_FOUND("RULE-008", "批量试算任务不存在", HttpStatus.NOT_FOUND),
    SIMULATION_FAILED("RULE-009", "批量试算执行失败", HttpStatus.UNPROCESSABLE_ENTITY),
    OUTPUT_INVALID("RULE-010", "规则输出无效：{0}", HttpStatus.UNPROCESSABLE_ENTITY);

    private final String code;
    private final String message;
    private final HttpStatus status;

    RuleErrors(String code, String message, HttpStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }

    public String code() {
        return code;
    }

    public String message() {
        return message;
    }

    public HttpStatus status() {
        return status;
    }
}
