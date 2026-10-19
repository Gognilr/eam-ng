package com.plant.eam.demo.web;

import com.plant.eam.demo.api.ApproverOption;
import com.plant.eam.demo.app.DemoRequestService;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile({"dev", "test"})
@RequestMapping("/api/v1/demo/approvers")
public class DemoApproverController {

    private final DemoRequestService demoRequestService;

    public DemoApproverController(DemoRequestService demoRequestService) {
        this.demoRequestService = demoRequestService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('demo:request:create')")
    public List<ApproverOption> list() {
        return demoRequestService.approvers();
    }
}
