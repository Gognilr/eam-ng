package com.plant.eam.spare.web;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import com.plant.eam.spare.app.*;
import com.plant.eam.spare.app.PartsCatalog.*;

@RestController
@Tag(name="parts")
@RequestMapping("/api/v1/spare/items")
public class CatalogController {

    private final PartsCatalog catalog;
    public CatalogController(PartsCatalog catalog){this.catalog=catalog;}
    @GetMapping @PreAuthorize("hasAuthority('spare:catalog:view')")
    @Operation(operationId="parts_current",summary="机旁目录、替代件与图片")
    public List<CatalogPart> current(){return catalog.list();}
    @PostMapping("/{id}/actions/{action}") @PreAuthorize("hasAuthority('spare:catalog:edit')")
    @Operation(operationId="parts_change",summary="登记图片或维护替代件")
    public CatalogPart change(@PathVariable UUID id,@PathVariable String action,@Valid @RequestBody PartLink input){return catalog.change(id,action,input);}
}
