package com.plant.eam.asset.app;

import com.plant.eam.asset.api.ClassPartApi;
import com.plant.eam.asset.api.ClassPartRef;
import com.plant.eam.asset.api.ClassificationApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.UserPrincipal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "Q-443：仅绑定所属分类查询部位，ClassificationApi前后核分类实时范围及同一可信身份")
public class ClassPartQueryService implements ClassPartApi {
    private final JdbcTemplate jdbc;
    private final ClassificationApi classifications;

    public ClassPartQueryService(JdbcTemplate jdbc, ClassificationApi classifications) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.classifications = Objects.requireNonNull(classifications);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ClassPartRef> list(UUID classId) {
        UUID actor = actor();
        classification(classId);
        // 规格：B01第9节class_part；查询结果的范围继承所属分类（Q-443）。
        List<ClassPartRef> rows =
                jdbc.query(
                        """
                select id,class_id,code,name,sort,enabled,version from asset.class_part
                where class_id=? order by sort,code,id
                """,
                        (rs, index) ->
                                new ClassPartRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("class_id", UUID.class),
                                        rs.getString("code"),
                                        rs.getString("name"),
                                        rs.getInt("sort"),
                                        rs.getBoolean("enabled"),
                                        rs.getInt("version")),
                        classId);
        if (!actor.equals(actor())) throw new BizException(CommonErrors.ACCESS_DENIED);
        classification(classId);
        if (!actor.equals(actor())) throw new BizException(CommonErrors.ACCESS_DENIED);
        return List.copyOf(rows);
    }

    private void classification(UUID classId) {
        if (classId == null) throw new BizException(CommonErrors.NOT_FOUND);
        var result = classifications.get(classId);
        if (result == null || !classId.equals(result.id()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private UUID actor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserPrincipal principal)
                || principal.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return principal.userId();
    }
}
