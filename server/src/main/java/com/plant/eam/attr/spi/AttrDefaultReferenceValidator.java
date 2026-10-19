package com.plant.eam.attr.spi;

/**
 * Q-492：保存方提供当前引用类型的真实授权校验；必须通过目标模块API核身份/对象范围及已确认引用规则。 批量值均须校验，锁按目标确定次序持有到业务事务结束。不得仅返回输入冒充生产归属验证。
 * 返回实际复核的同一上下文；无提供方/重复提供方/缺错回执失败关闭。
 */
public interface AttrDefaultReferenceValidator {
    String fieldType();

    /** 真实型号适配器只接受拥有方已捕获的型号上下文；旧无型号入口继续失败关闭。 */
    default boolean supports(AttrDefaultReferenceContext context) {
        return true;
    }

    AttrDefaultReferenceContext requireAllowed(AttrDefaultReferenceContext context);

    /** Q-496：文件须由真实拥有方绑定；未实现者不得返回成功。 */
    default AttrDefaultReferenceContext bind(AttrDefaultReferenceContext context) {
        throw new com.plant.eam.common.api.BizException(
                com.plant.eam.common.CommonErrors.ACCESS_DENIED);
    }
}
