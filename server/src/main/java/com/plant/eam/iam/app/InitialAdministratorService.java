package com.plant.eam.iam.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.InitialAdministratorApi;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.spi.InitialAdministratorRoleGrant;
import com.plant.eam.iam.spi.LocalBootstrapOperator;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InitialAdministratorService implements InitialAdministratorApi {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_PASSWORD_INPUT_LIMIT = 4096;

    private final JdbcTemplate jdbc;
    private final ObjectProvider<LocalBootstrapOperator> operators;
    private final ObjectProvider<InitialAdministratorRoleGrant> grants;
    private final PasswordPolicyService policy;
    private final PasswordEncoder encoder;
    private final AuditApi audit;
    private final Clock clock;
    private final Ids ids;

    public InitialAdministratorService(
            JdbcTemplate jdbc,
            ObjectProvider<LocalBootstrapOperator> operators,
            ObjectProvider<InitialAdministratorRoleGrant> grants,
            PasswordPolicyService policy,
            PasswordEncoder encoder,
            AuditApi audit,
            Clock clock,
            Ids ids) {
        this.jdbc = jdbc;
        this.operators = operators;
        this.grants = grants;
        this.policy = policy;
        this.encoder = encoder;
        this.audit = audit;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    @Transactional
    public UUID initialize(String username, char[] initialPassword) {
        try {
            LocalBootstrapOperator operator = operators.getIfUnique();
            InitialAdministratorRoleGrant grant = grants.getIfUnique();
            if (operator == null || grant == null)
                throw new BizException(IamErrors.BOOTSTRAP_UNAVAILABLE);
            String operatorSid = operator.requireAdministratorSid();
            if (operatorSid == null
                    || !operatorSid.matches("S-1-5-21-[0-9]+-[0-9]+-[0-9]+-[0-9]+")) {
                throw new BizException(IamErrors.BOOTSTRAP_UNAVAILABLE);
            }
            if (username == null
                    || !username.matches("[A-Za-z][A-Za-z0-9._-]{2,49}")
                    // hardcode-ok: Q-416：4096字符材料预算，口令规则仍调用policy/ParamApi。
                    || initialPassword == null
                    || initialPassword.length == 0
                    || initialPassword.length > PROTOCOL_PASSWORD_INPUT_LIMIT) {
                throw new BizException(IamErrors.BOOTSTRAP_UNAVAILABLE);
            }
            String password = new String(initialPassword);
            policy.requireCompliant(password);
            // 空库限定与并发建账号互斥；不只检查 ACTIVE，停用账号仍阻止重新引导。
            jdbc.execute("lock table sys.iam_user in exclusive mode");
            Boolean initialized =
                    jdbc.queryForObject(
                            "select exists(select 1 from sys.iam_user) or exists(select 1 from sys.iam_initialization)",
                            Boolean.class);
            if (!Boolean.FALSE.equals(initialized))
                throw new BizException(IamErrors.BOOTSTRAP_ALREADY_CLOSED);
            UUID userId = ids.newId();
            OffsetDateTime now = OffsetDateTime.now(clock);
            jdbc.update(
                    "insert into sys.iam_user(id,created_at,created_by,username,user_type,status,password_hash,password_changed_at,must_change_password) values(?,?,?,?,'SYSTEM','ACTIVE',?,?,true)",
                    userId,
                    now,
                    userId,
                    username,
                    encoder.encode(password),
                    now);
            grant.grantConfiguredAdministrator(userId);
            jdbc.update(
                    "insert into sys.iam_initialization(id,created_at,created_by,singleton,user_id,operator_sid) values(?,?,?,true,?,?)",
                    ids.newId(),
                    now,
                    userId,
                    userId,
                    operatorSid);
            audit.log(
                    new AuditCommand(
                            "OPERATION",
                            "iam.bootstrap.initialize",
                            "iam",
                            null,
                            userId,
                            userId,
                            username,
                            "已完成一次性初始管理员建立",
                            Map.of("source", "LOCAL_ADMINISTRATOR")));
            return userId;
        } finally {
            if (initialPassword != null) Arrays.fill(initialPassword, '\0');
        }
    }
}
