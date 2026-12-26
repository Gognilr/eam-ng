package com.plant.eam.asset.web;

import com.plant.eam.asset.api.AssetScanView;
import com.plant.eam.asset.app.AssetScanService;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize("isAuthenticated()")
public class AssetScanController {
    private final AssetScanService scans;

    public AssetScanController(AssetScanService scans) {
        this.scans = scans;
    }

    @GetMapping("/api/v1/asset/scan")
    @Operation(operationId = "asset_scan_get", summary = "按设备码或位置码读取当前简卡")
    @Parameter(
            name = "content",
            in = ParameterIn.QUERY,
            required = true,
            schema = @Schema(type = "string", pattern = AssetScanService.CONTENT))
    public AssetScanView web(HttpServletRequest request) {
        return scans.scan(content(request), false);
    }

    @GetMapping("/mapi/v1/asset/scan")
    @Operation(operationId = "asset_scan_mobile", summary = "本人在已认证终端按单码读取当前简卡")
    @Parameter(
            name = "content",
            in = ParameterIn.QUERY,
            required = true,
            schema = @Schema(type = "string", pattern = AssetScanService.CONTENT))
    public AssetScanView mobile(HttpServletRequest request) {
        return scans.scan(content(request), true);
    }

    private static String content(HttpServletRequest request) {
        // 保留参数个数和原始空白。拒绝多值、别名和附带检索条件，不让绑定异常带出原码。
        String query = request.getQueryString();
        if (query == null || query.indexOf('&') >= 0 || request.getParameterMap().size() != 1)
            throw new BizException(CommonErrors.BAD_REQUEST);
        String[] values = request.getParameterValues("content");
        if (values == null || values.length != 1) throw new BizException(CommonErrors.BAD_REQUEST);
        return values[0];
    }
}
