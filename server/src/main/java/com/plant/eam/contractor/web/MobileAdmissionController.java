package com.plant.eam.contractor.web;

import com.plant.eam.contractor.app.*;
import com.plant.eam.contractor.app.AdmissionDesk.*;
import com.plant.eam.contractor.app.ExamDesk.*;
import com.plant.eam.contractor.app.RegistrationDesk.*;
import com.plant.eam.knowledge.api.CoursewareApi.Course;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "mobileContractor")
@RequestMapping("/mapi/v1/contractor")
@PreAuthorize("isAuthenticated()")
public class MobileAdmissionController {
    private final AdmissionDesk desk;
    private final RegistrationDesk people;
    private final ExamDesk exams;
    @org.springframework.beans.factory.annotation.Autowired private GateStation station;

    @GetMapping("/gate/window")
    // hardcode-ok: 已发布 mobileContractor_gateWindow 的 OpenAPI 缓存说明，实际权限由原机身份核定。
    @Operation(operationId = "mobileContractor_gateWindow", summary = "按原人原机替换门卫核验缓存")
    @PreAuthorize("hasAuthority('contractor:gate:operate')")
    public GateForms.GateWindow gateWindow() {
        return station.window(true, null);
    }

    @PostMapping("/gate/record")
    @Operation(operationId = "mobileContractor_gateRecord", summary = "按原号同步人员和逐行物资核验")
    @PreAuthorize("hasAuthority('contractor:gate:operate')")
    public GateForms.GateReceipt gateRecord(@Valid @RequestBody GateForms.GateWrite input) {
        return station.write(true, input);
    }

    @GetMapping("/passes/verify")
    // hardcode-ok: 已发布 mobileContractor_passVerify 的 OpenAPI 接口说明，核验仍按原权限执行。
    @Operation(operationId = "mobileContractor_passVerify", summary = "门卫在线核验准入证")
    @PreAuthorize("hasAuthority('contractor:gate:operate')")
    public GateForms.GateWindow verifyPass(@RequestParam UUID token) {
        return station.window(true, "EAM1:PASS:" + token);
    }

    public MobileAdmissionController(AdmissionDesk desk, RegistrationDesk people, ExamDesk exams) {
        this.desk = desk;
        this.people = people;
        this.exams = exams;
    }

    @GetMapping("/rights")
    @Operation(operationId = "mobileContractor_rights", summary = "本终端允许的实名与培训任务")
    public TerminalRights rights() {
        return people.rights();
    }

    @GetMapping("/companies")
    @Operation(operationId = "mobileContractor_companies", summary = "可见单位名录")
    @PreAuthorize("hasAuthority('contractor:company:view')")
    public CompanyList companies() {
        return new CompanyList(desk.companies());
    }

    @GetMapping("/companies/{id}")
    @Operation(operationId = "mobileContractor_dossier", summary = "单位及人员档案")
    @PreAuthorize("hasAuthority('contractor:company:view')")
    public Dossier dossier(@PathVariable UUID id) {
        return desk.dossier(id);
    }

    @GetMapping("/exam-schemes")
    @Operation(operationId = "mobileContractor_schemes", summary = "培训方案")
    public SchemeList schemes() {
        return new SchemeList(exams.schemes());
    }

    @GetMapping("/notices")
    @Operation(operationId = "mobileContractor_notices", summary = "受控告知原件")
    @PreAuthorize("hasAuthority('contractor:person:edit')")
    public NoticeList notices() {
        return new NoticeList(people.notices());
    }

    @PostMapping("/consents")
    @Operation(operationId = "mobileContractor_consent", summary = "现场手写告知同意")
    @PreAuthorize("hasAuthority('contractor:person:edit')")
    public RegistrationReceipt consent(@Valid @RequestBody ConsentForm input) {
        return new RegistrationReceipt(people.consent(input));
    }

    @PostMapping("/persons")
    @Operation(operationId = "mobileContractor_enroll", summary = "按本次同意建档")
    @PreAuthorize("hasAuthority('contractor:person:edit')")
    public RegistrationReceipt enroll(@Valid @RequestBody Registration input) {
        return new RegistrationReceipt(people.enroll(input));
    }

    @PostMapping("/persons/{id}/actions/verify")
    @Operation(operationId = "mobileContractor_verify", summary = "监考人核身")
    @PreAuthorize("hasAuthority('contractor:exam:proctor')")
    public Portrait verify(@PathVariable UUID id, @Valid @RequestBody IdentityCheck input) {
        return people.verify(id, input);
    }

    @GetMapping("/exam-schemes/{id}/course")
    @Operation(operationId = "mobileContractor_course", summary = "原版课件")
    @PreAuthorize("hasAuthority('contractor:exam:proctor')")
    public Course course(@PathVariable UUID id) {
        return exams.course(id);
    }

    @PostMapping("/exams/start")
    @Operation(operationId = "mobileContractor_start", summary = "实名在线组卷")
    @PreAuthorize("hasAuthority('contractor:exam:proctor')")
    public Sitting start(@Valid @RequestBody StartExam input) {
        return exams.start(input);
    }

    @GetMapping("/exams/pending")
    @Operation(operationId = "mobileContractor_pending", summary = "本机未交原卷")
    @PreAuthorize("hasAuthority('contractor:exam:proctor')")
    public SittingList pending() {
        return new SittingList(exams.pending());
    }

    @PostMapping("/exams/{id}/actions/submit")
    @Operation(operationId = "mobileContractor_submit", summary = "交卷和幂等判分")
    @PreAuthorize("hasAuthority('contractor:exam:proctor')")
    public ExamResult submit(@PathVariable UUID id, @Valid @RequestBody Submission input) {
        return exams.submit(id, input);
    }

    public record CompanyList(List<Company> items) {}

    public record NoticeList(List<Course> items) {}

    public record SchemeList(List<Scheme> items) {}

    public record SittingList(List<Sitting> items) {}

    public record RegistrationReceipt(UUID value) {}
}
