package com.plant.eam.asset.web;

import com.plant.eam.asset.api.EquipmentLedgerPage;
import com.plant.eam.asset.api.EquipmentLedgerSearch;
import com.plant.eam.asset.app.EquipmentLedgerQueryService;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.*;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/v1/asset/equipments/ledger")
public class EquipmentLedgerSearchController {
    // 局部严格解析。条件数值从原始 JSON 直接读为十进制，禁止未知字段及重复键覆盖。
    private static final JsonMapper JSON =
            JsonMapper.builder()
                    .enable(
                            DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS,
                            DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                            DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
                    .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                    .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .build();
    private final EquipmentLedgerQueryService query;

    public EquipmentLedgerSearchController(EquipmentLedgerQueryService query) {
        this.query = query;
    }

    @PostMapping(value = "/search", consumes = "application/json")
    @PreAuthorize("hasAuthority('asset:equipment:view') and hasAuthority('asset:class:view')")
    @Operation(
            operationId = "asset_equipment_ledger_search",
            summary = "只读查询单个可见子类的台账参数，按位置查询另核位置查看权限",
            requestBody =
                    @io.swagger.v3.oas.annotations.parameters.RequestBody(
                            required = true,
                            content =
                                    @Content(
                                            mediaType = "application/json",
                                            schema =
                                                    @Schema(
                                                            implementation =
                                                                    EquipmentLedgerSearch.class))))
    public EquipmentLedgerPage search(@RequestBody byte[] body, HttpServletRequest request) {
        if (request.getParameterMap().keySet().stream().anyMatch(key -> !"_csrf".equals(key)))
            throw new BizException(CommonErrors.BAD_REQUEST);
        EquipmentLedgerSearch search;
        try {
            search = JSON.readValue(body, EquipmentLedgerSearch.class);
        } catch (JacksonException invalid) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        return query.search(search);
    }
}
