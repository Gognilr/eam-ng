package com.plant.eam.contractor.app;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;

public abstract class MovementScenarioFixture extends AuthzScenarioSupport {
    UUID pass, line;
    MaterialLedger ledger;

    @BeforeEach
    protected void setup() {
        ledger = new MaterialLedger(authzJdbc);
        var user = createDemoUsers();
        pass =
                authzJdbc.queryForObject(
                        """
            insert into contractor.material_pass(doc_no,nature,sub_kind,status,owner_org_id,specialty_code,company_name,reason,created_by)
            values(?,'EXTERNAL','GOODS','REGISTERED',?,'S-A','虚构单位','虚构',?) returning id
            """,
                        UUID.class,
                        UUID.randomUUID().toString(),
                        user.authorOrgId(),
                        user.authorUserId());
        line =
                authzJdbc.queryForObject(
                        """
            insert into contractor.material_line(pass_id,name,unit,qty_planned,created_by)
            values(?,'虚构工具','件',10,?) returning id
            """,
                        UUID.class,
                        pass,
                        user.authorUserId());
    }

    String apply(String direction, int count, String serial) {
        return ledger.apply(
                pass,
                direction,
                List.of(new GateForms.Pick(line, BigDecimal.valueOf(count), serial)));
    }

    protected final void verifySplit() {
        assertThat(apply("IN", 10, null)).isEqualTo("IN_PLANT");
        assertThat(apply("OUT", 6, null)).isEqualTo("IN_PLANT");
        assertThatThrownBy(() -> apply("OUT", 5, null)).isInstanceOf(BizException.class);
        assertThat(ledger.lines(pass).getFirst().remaining()).isEqualByComparingTo("4");
        assertThat(apply("OUT", 4, null)).isEqualTo("CLOSED");
        assertThatThrownBy(() -> apply("OUT", 1, null)).isInstanceOf(BizException.class);
    }

    protected final void verifyApproval() {
        authzJdbc.update(
                "update contractor.material_pass set nature='PLANT_OUT',status='REVIEWING',sub_kind='LOAN' where id=?",
                pass);
        assertThatThrownBy(() -> apply("OUT", 1, null)).isInstanceOf(BizException.class);
        authzJdbc.update("update contractor.material_pass set status='APPROVED' where id=?", pass);
        line = UUID.randomUUID();
        assertThatThrownBy(() -> apply("OUT", 1, null)).isInstanceOf(BizException.class);
        assertThat(ledger.lines(pass).getFirst().outbound()).isZero();
    }

    protected final void verifyOriginal() {
        authzJdbc.update(
                "update contractor.material_pass set nature='PLANT_OUT',status='APPROVED',sub_kind='OUTSOURCE_REPAIR',needs_return=true,expected_back=? where id=?",
                java.time.LocalDate.of(2099, 1, 1),
                pass);
        authzJdbc.update(
                "update contractor.material_line set serial_no='C-17',qty_planned=1 where id=?",
                line);
        assertThat(apply("OUT", 1, "C-17")).isEqualTo("OUT");
        assertThatThrownBy(() -> apply("RETURN", 1, "C-19")).isInstanceOf(BizException.class);
        assertThat(ledger.lines(pass).getFirst().returned()).isZero();
        assertThat(apply("RETURN", 1, "C-17")).isEqualTo("CLOSED");
    }

    protected final void verifyRollback() {
        var point =
                authzJdbc.execute(
                        (org.springframework.jdbc.core.ConnectionCallback<java.sql.Savepoint>)
                                c -> c.setSavepoint());
        apply("IN", 10, null);
        authzJdbc.execute(
                (org.springframework.jdbc.core.ConnectionCallback<Void>)
                        c -> {
                            c.rollback(point);
                            return null;
                        });
        assertThat(ledger.lines(pass).getFirst().received()).isZero();
    }
}
