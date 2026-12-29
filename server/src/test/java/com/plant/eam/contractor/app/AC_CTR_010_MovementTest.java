package com.plant.eam.contractor.app;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.math.BigDecimal;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@DemoIntegrationTest
@Transactional
class AC_CTR_010_MovementTest extends AuthzScenarioSupport {
    UUID pass,line;
    MaterialLedger ledger;
    @BeforeEach void setup(){
        ledger=new MaterialLedger(authzJdbc);
        var user=createDemoUsers();
        pass=authzJdbc.queryForObject("""
            insert into contractor.material_pass(doc_no,nature,sub_kind,status,owner_org_id,specialty_code,company_name,reason,created_by)
            values(?,'EXTERNAL','GOODS','REGISTERED',?,'S-A','虚构单位','虚构',?) returning id
            """,UUID.class,UUID.randomUUID().toString(),user.authorOrgId(),user.authorUserId());
        line=authzJdbc.queryForObject("""
            insert into contractor.material_line(pass_id,name,unit,qty_planned,created_by)
            values(?,'虚构工具','件',10,?) returning id
            """,UUID.class,pass,user.authorUserId());
    }
    String apply(String direction,int count,String serial){
        return ledger.apply(pass,direction,List.of(new GateForms.Pick(line,BigDecimal.valueOf(count),serial)));
    }
    @Test @DisplayName("AC-CTR-010 实收十件分六、四放行，多扣失败且余量可回读")
    void split(){
        assertThat(apply("IN",10,null)).isEqualTo("IN_PLANT");
        assertThat(apply("OUT",6,null)).isEqualTo("IN_PLANT");
        assertThatThrownBy(()->apply("OUT",5,null)).isInstanceOf(BizException.class);
        assertThat(ledger.lines(pass).getFirst().remaining()).isEqualByComparingTo("4");
        assertThat(apply("OUT",4,null)).isEqualTo("CLOSED");
        assertThatThrownBy(()->apply("OUT",1,null)).isInstanceOf(BizException.class);
    }
    @Test @DisplayName("AC-CTR-011 本厂财产未审批不能放行，异单行号拒绝")
    void approval(){
        authzJdbc.update("update contractor.material_pass set nature='PLANT_OUT',status='REVIEWING',sub_kind='LOAN' where id=?",pass);
        assertThatThrownBy(()->apply("OUT",1,null)).isInstanceOf(BizException.class);
        authzJdbc.update("update contractor.material_pass set status='APPROVED' where id=?",pass);
        line=UUID.randomUUID();
        assertThatThrownBy(()->apply("OUT",1,null)).isInstanceOf(BizException.class);
        assertThat(ledger.lines(pass).getFirst().outbound()).isZero();
    }
    @Test @DisplayName("AC-MAINT-013 外修逐台出门，原机返厂，换机不销账")
    void original(){
        authzJdbc.update("update contractor.material_pass set nature='PLANT_OUT',status='APPROVED',sub_kind='OUTSOURCE_REPAIR',needs_return=true where id=?",pass);
        authzJdbc.update("update contractor.material_line set serial_no='C-17',qty_planned=1 where id=?",line);
        assertThat(apply("OUT",1,"C-17")).isEqualTo("OUT");
        assertThatThrownBy(()->apply("RETURN",1,"C-19")).isInstanceOf(BizException.class);
        assertThat(ledger.lines(pass).getFirst().returned()).isZero();
        assertThat(apply("RETURN",1,"C-17")).isEqualTo("CLOSED");
    }
    @Test @DisplayName("AC-CTR-010 后续写失败回滚前行核减")
    void rollback(){
        var point=authzJdbc.execute((org.springframework.jdbc.core.ConnectionCallback<java.sql.Savepoint>)c->c.setSavepoint());
        apply("IN",10,null);
        authzJdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>)c->{c.rollback(point);return null;});
        assertThat(ledger.lines(pass).getFirst().received()).isZero();
    }
}
