package com.plant.eam.search.web;

import com.plant.eam.search.api.SearchPage;
import com.plant.eam.search.app.SearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "mobileKnowledge")
@RequestMapping("/mapi/v1/knowledge")
@PreAuthorize("isAuthenticated()")
class MobileDocumentSearchController {
    private final SearchService search;

    MobileDocumentSearchController(SearchService search) {
        this.search = search;
    }

    @GetMapping("/search")
    @Operation(operationId = "mobileKnowledge_search", summary = "按当前权限查询资料与故障案例")
    public SearchPage query(@RequestParam String q, @RequestParam int page) {
        return search.query(q, List.of("KB_DOC", "WO", "DRAWING"), page, 20);
    }
}
