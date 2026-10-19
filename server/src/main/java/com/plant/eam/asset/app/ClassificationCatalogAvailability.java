package com.plant.eam.asset.app;

import com.plant.eam.asset.api.ClassificationRef;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.config.api.DictionaryApi;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** 规格：Q-475。调用者先核分类范围；历史读取不因配置停用而拒绝。 */
@Component
@NoDataScope(reason = "Q-475：仅核已授权分类的目录可用性，专业通过config API，资产域由asset拥有，不输出目录信息")
public class ClassificationCatalogAvailability {
    private final AssetDomainConfiguration domains;
    private final DictionaryApi dictionary;

    public ClassificationCatalogAvailability(
            AssetDomainConfiguration domains, DictionaryApi dictionary) {
        this.domains = Objects.requireNonNull(domains);
        this.dictionary = Objects.requireNonNull(dictionary);
    }

    public void requireEnabled(ClassificationRef row) {
        if (row == null) throw denied();
        domains.requireEnabled(row.domainCode());
        var item = dictionary.requireEnabledForReference("SPECIALTY", row.specialtyCode());
        if (item == null || !Objects.equals(row.specialtyCode(), item.code()) || !item.enabled())
            throw denied();
    }

    public boolean available(ClassificationRef row) {
        if (row == null) throw denied();
        if (!domains.enabled(row.domainCode())) return false;
        var item = dictionary.item("SPECIALTY", row.specialtyCode());
        if (item == null) throw denied();
        if (item.isEmpty()) return false;
        if (!Objects.equals(row.specialtyCode(), item.get().code())) throw denied();
        return item.get().enabled();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    /** Q-487：新增种类引用只接受SE_CATALOG的启用根项，目录表仍由config拥有。 */
    public void requireSpecialEquipmentKind(ClassificationRef row, String code) {
        requireEnabled(row);
        var item = dictionary.requireEnabledForReference("SE_CATALOG", code);
        if (item == null || !Objects.equals(code, item.code()) || !item.enabled()) throw denied();
        if (item.parentCode() != null)
            throw new BizException(
                    com.plant.eam.asset.domain.AssetErrors.CLASSIFICATION_POLICY_INVALID);
    }
}
