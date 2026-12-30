package com.plant.eam.contractor.web;

import com.plant.eam.contractor.app.*;
import com.plant.eam.contractor.app.AdmissionDesk.*;
import com.plant.eam.contractor.app.ExamDesk.*;
import com.plant.eam.contractor.app.RegistrationDesk.*;
import com.plant.eam.org.api.CertificateTypeApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "contractor")
@RequestMapping("/api/v1/contractor")
@PreAuthorize("isAuthenticated()")
public class ContractorController {
    private final AdmissionDesk desk;
    private final RegistrationDesk people;
    private final ExamDesk exams;

    public ContractorController(AdmissionDesk desk, RegistrationDesk people, ExamDesk exams) {
        this.desk = desk;
        this.people = people;
        this.exams = exams;
    }

    @GetMapping("/companies")
    @Operation(operationId = "contractor_companies", summary = "可见单位名录")
    @PreAuthorize("hasAuthority('contractor:company:view')")
    public List<Company> companies() {
        return desk.companies();
    }

    @GetMapping("/companies/{id}")
    @Operation(operationId = "contractor_dossier", summary = "单位及人员档案")
    @PreAuthorize("hasAuthority('contractor:company:view')")
    public Dossier dossier(@PathVariable UUID id) {
        return desk.dossier(id);
    }

    @GetMapping("/exam-schemes")
    @Operation(operationId = "contractor_schemes", summary = "培训方案")
    public List<Scheme> schemes() {
        return exams.schemes();
    }

    @PostMapping("/companies")
    @Operation(operationId = "contractor_create", summary = "新建承包商")
    @PreAuthorize("hasAuthority('contractor:company:edit')")
    public Company create(@Valid @RequestBody CompanyForm input) {
        return desk.save(null, input);
    }

    @PutMapping("/companies/{id}")
    @Operation(operationId = "contractor_update", summary = "更新单位和驻厂映射")
    @PreAuthorize("hasAuthority('contractor:company:edit')")
    public Company update(@PathVariable UUID id, @Valid @RequestBody CompanyForm input) {
        return desk.save(id, input);
    }

    @PostMapping("/companies/{id}/actions/submit")
    @Operation(operationId = "contractor_submit", summary = "提交首次准入或复审")
    @PreAuthorize("hasAuthority('contractor:company:edit')")
    public UUID submit(@PathVariable UUID id, @Valid @RequestBody AdmissionRequest input) {
        return desk.submit(id, input);
    }

    @GetMapping("/admissions/{id}")
    @Operation(operationId = "contractor_admission", summary = "审批回读单位")
    @PreAuthorize("hasAuthority('contractor:company:view')")
    public UUID admission(@PathVariable UUID id) {
        return desk.admission(id);
    }

    @PostMapping("/companies/{id}/evaluations")
    @Operation(operationId = "contractor_evaluate", summary = "年度或项目评价")
    @PreAuthorize("hasAuthority('contractor:company:edit')")
    public UUID evaluate(@PathVariable UUID id, @Valid @RequestBody Assessment input) {
        return desk.evaluate(id, input);
    }

    @PostMapping("/companies/{id}/credentials")
    @Operation(operationId = "contractor_credential", summary = "登记资质、证书和保险")
    public UUID credential(@PathVariable UUID id, @Valid @RequestBody CredentialForm input) {
        return desk.credential(id, input);
    }

    @GetMapping("/certificate-types")
    @Operation(operationId = "contractor_types", summary = "当前证书类型")
    @PreAuthorize("hasAuthority('contractor:person:view')")
    public List<CertificateTypeApi.Type> types() {
        return desk.types();
    }

    @PostMapping("/companies/{id}/blacklist")
    @Operation(operationId = "contractor_block", summary = "登记限制")
    @PreAuthorize("hasAuthority('contractor:blacklist:edit')")
    public UUID block(@PathVariable UUID id, @Valid @RequestBody Restriction input) {
        return desk.blacklist(id, input);
    }

    @PostMapping("/blacklist/{id}/actions/lift")
    @Operation(operationId = "contractor_lift", summary = "解除原条目")
    @PreAuthorize("hasAuthority('contractor:blacklist:edit')")
    public UUID lift(@PathVariable UUID id, @Valid @RequestBody Restriction input) {
        return desk.lift(id, input);
    }

    @PostMapping("/persons/{id}/actions/reveal")
    @Operation(operationId = "contractor_reveal", summary = "审计后显示完整号码")
    @PreAuthorize("hasAuthority('contractor:pii:reveal')")
    public Identity reveal(@PathVariable UUID id) {
        return desk.reveal(id);
    }

    @PostMapping("/exam-schemes")
    @Operation(operationId = "contractor_scheme", summary = "登记考试方案原件")
    @PreAuthorize("hasAuthority('contractor:exam:edit')")
    public UUID scheme(@Valid @RequestBody SchemeInput input) {
        return exams.create(input);
    }

    @GetMapping("/training-records")
    @Operation(operationId = "contractor_records", summary = "人员历次成绩")
    @PreAuthorize("hasAuthority('contractor:exam:view')")
    public List<ExamResult> records(@RequestParam UUID personId) {
        return exams.records(personId);
    }
}
