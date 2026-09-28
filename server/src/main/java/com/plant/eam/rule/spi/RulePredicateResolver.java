package com.plant.eam.rule.spi;

import com.plant.eam.common.module.RuleFactType;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.SqlField;
import com.plant.eam.rule.api.SqlFragment;
import java.util.Optional;

/** 由事实所属模块实现的关系运算求值与白名单 SQL 编译扩展。 */
public interface RulePredicateResolver {
    boolean supports(RuleFactType factType, String operator);

    boolean evaluate(String factKey, Object actual, Object expected, Facts facts);

    Optional<SqlFragment> compile(String factKey, String operator, SqlField field, Object expected);
}
