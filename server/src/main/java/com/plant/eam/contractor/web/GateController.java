package com.plant.eam.contractor.web;

import com.plant.eam.contractor.app.*;
import com.plant.eam.contractor.app.GateForms.*;
import com.plant.eam.contractor.app.GateForms.Mapping;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/contractor")
@Tag(name = "contractorGate")
@PreAuthorize("isAuthenticated()")
public class GateController {
    private final EntryDesk entries;
    private final MaterialDesk goods;
    private final GateStation station;
    private final AccessDesk desk;
    private final ContractorAccess access;

    public GateController(
            EntryDesk entries,
            MaterialDesk goods,
            GateStation station,
            AccessDesk desk,
            ContractorAccess access) {
        this.entries = entries;
        this.goods = goods;
        this.station = station;
        this.desk = desk;
        this.access = access;
    }

    @GetMapping("/entries")
    @PreAuthorize("hasAuthority('contractor:entry:view')")
    @Operation(operationId = "contractorGate_entries", summary = "属地申请及原审批")
    public List<EntryCard> entries(@RequestParam(required = false) UUID id) {
        return entries.entries(id);
    }

    @PostMapping("/entries")
    @PreAuthorize("hasAuthority('contractor:entry:apply')")
    @Operation(operationId = "contractorGate_create", summary = "登记实名入厂")
    public GateReceipt create(@Valid @RequestBody EntryInput input) {
        return entries.create(input);
    }

    @PostMapping("/entries/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('contractor:entry:view')")
    @Operation(operationId = "contractorGate_apply", summary = "申请、综治送审、制证与清退")
    public GateReceipt apply(
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody GateCommand input) {
        return entries.action(id, action, input);
    }

    @GetMapping("/passes")
    @PreAuthorize("hasAuthority('contractor:pass:view')")
    @Operation(operationId = "contractorGate_badges", summary = "回读准入证")
    public List<Badge> badges() {
        return station.badges(false, null);
    }

    @PostMapping("/passes/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('contractor:pass:issue')")
    @Operation(operationId = "contractorGate_invalidate", summary = "暂停或撤销")
    public GateReceipt invalidate(
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody GateCommand input) {
        return station.invalidate(id, action, input);
    }

    @GetMapping("/materials")
    @PreAuthorize("hasAuthority('contractor:material:view')")
    @Operation(operationId = "contractorGate_materials", summary = "逐行物资台账")
    public List<MaterialCard> materials(@RequestParam(required = false) UUID id) {
        return goods.materials(id, false);
    }

    @PostMapping("/materials")
    @PreAuthorize("hasAuthority('contractor:material:apply')")
    @Operation(operationId = "contractorGate_register", summary = "登记物资")
    public GateReceipt register(@Valid @RequestBody MaterialInput input) {
        return goods.register(input);
    }

    @PostMapping("/materials/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('contractor:material:apply')")
    @Operation(operationId = "contractorGate_submit", summary = "放行单送审或取消")
    public GateReceipt submit(
            @PathVariable UUID id,
            @PathVariable String action,
            @Valid @RequestBody GateCommand input) {
        return goods.action(id, action, input);
    }

    @GetMapping(value = "/materials/{id}/moves/{move}/photo", produces = "image/jpeg")
    @PreAuthorize("hasAuthority('contractor:material:view')")
    @Operation(operationId = "contractorGate_photo", summary = "异常原图")
    public byte[] photo(@PathVariable UUID id, @PathVariable UUID move) {
        return goods.photo(id, move);
    }

    @GetMapping(value = "/materials/{id}/qr", produces = "image/png")
    @PreAuthorize("hasAuthority('contractor:material:view')")
    @Operation(operationId = "contractorGate_materialQr", summary = "物资码")
    public byte[] materialQr(@PathVariable UUID id) {
        return station.qr(id, true);
    }

    @GetMapping(value = "/passes/{id}/qr", produces = "image/png")
    @PreAuthorize("hasAuthority('contractor:pass:view')")
    @Operation(operationId = "contractorGate_badgeQr", summary = "准入证码")
    public byte[] badgeQr(@PathVariable UUID id) {
        return station.qr(id, false);
    }

    @PostMapping("/gate/verify")
    @PreAuthorize("hasAuthority('contractor:gate:operate')")
    // hardcode-ok: 已发布 contractorGate_verify 的 OpenAPI 操作说明，指核验入口，不参与身份判断。
    @Operation(operationId = "contractorGate_verify", summary = "门卫核验原证或物资码")
    public GateWindow verify(@RequestBody GateLookup input) {
        return station.window(false, java.util.Objects.requireNonNullElse(input.code(), ""));
    }

    @PostMapping("/gate/record")
    @PreAuthorize("hasAuthority('contractor:gate:operate')")
    // hardcode-ok: 已发布 contractorGate_record 的 OpenAPI 操作说明，指登记入口，不指定操作者。
    @Operation(operationId = "contractorGate_record", summary = "门卫登记进出")
    public GateReceipt record(@Valid @RequestBody GateWrite input) {
        return station.write(false, input);
    }

    @GetMapping("/presence")
    @PreAuthorize("hasAuthority('contractor:presence:view')")
    @Operation(operationId = "contractorGate_presence", summary = "在场、通行和人次")
    public Muster presence(
            @RequestParam(required = false) UUID location,
            @RequestParam(required = false) UUID company,
            @RequestParam(required = false) UUID entry,
            @RequestParam LocalDate day) {
        return station.muster(location, company, entry, day);
    }

    @PostMapping(
            value = "/presence/muster",
            produces = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    @PreAuthorize("hasAuthority('contractor:presence:view')")
    @Operation(operationId = "contractorGate_muster", summary = "按区域导出当前应急清点名单")
    public byte[] muster(
            @RequestParam(required = false) UUID location,
            @RequestParam(required = false) UUID company,
            @RequestParam(required = false) UUID entry,
            @RequestParam LocalDate day) {
        return station.export(location, company, entry, day);
    }

    @GetMapping("/access-groups")
    @PreAuthorize("hasAuthority('contractor:access:config')")
    @Operation(operationId = "contractorGate_access", summary = "授权回执与差异")
    public AccessReport access() {
        return desk.report();
    }

    @PostMapping("/access-groups")
    @PreAuthorize("hasAuthority('contractor:access:config')")
    @Operation(operationId = "contractorGate_mapping", summary = "配置区域与权限组")
    public void mapping(@Valid @RequestBody Mapping input) {
        desk.map(false, input);
    }

    @PostMapping(value = "/access/export", produces = "application/zip")
    @PreAuthorize("hasAuthority('contractor:access:config')")
    @Operation(operationId = "contractorGate_export", summary = "门禁名单与照片交换包")
    public byte[] export() {
        return desk.export();
    }

    @PostMapping("/access-events")
    @PreAuthorize("hasAuthority('contractor:access:config')")
    @Operation(operationId = "contractorGate_events", summary = "导入已确认的通行记录")
    public void events(@Valid @RequestBody EventFile input) {
        desk.events(input);
    }

    @GetMapping("/cameras")
    @PreAuthorize("hasAuthority('contractor:video:config')")
    @Operation(operationId = "contractorGate_cameras", summary = "摄像头覆盖区域")
    public List<GateMap> cameras() {
        return desk.maps(true);
    }

    @PostMapping("/cameras")
    @PreAuthorize("hasAuthority('contractor:video:config')")
    @Operation(operationId = "contractorGate_camera", summary = "配置区域摄像头")
    public void camera(@Valid @RequestBody Mapping input) {
        desk.map(true, input);
    }

    @GetMapping("/video/live")
    @PreAuthorize("hasAuthority('contractor:video:view')")
    @Operation(operationId = "contractorGate_video", summary = "受控实时或回放地址")
    public VideoLink video(
            @RequestParam UUID locationId, @RequestParam(required = false) OffsetDateTime at) {
        return desk.playback(locationId, at)
                .map(url -> new VideoLink(true, url))
                .orElse(new VideoLink(false, null));
    }
}
