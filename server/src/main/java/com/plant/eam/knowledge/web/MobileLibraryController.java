package com.plant.eam.knowledge.web;

import com.plant.eam.knowledge.app.*;
import com.plant.eam.knowledge.app.ControlledLibrary.*;
import com.plant.eam.knowledge.app.ReadingCampaigns.*;
import com.plant.eam.knowledge.app.TrainingLibrary.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "mobileKnowledge")
@RequestMapping("/mapi/v1/knowledge")
@PreAuthorize("isAuthenticated()")
public class MobileLibraryController {
    private final ControlledLibrary docs;
    private final ReadingCampaigns reading;
    private final TrainingLibrary training;

    public MobileLibraryController(
            ControlledLibrary docs, ReadingCampaigns reading, TrainingLibrary training) {
        this.docs = docs;
        this.reading = reading;
        this.training = training;
    }

    @GetMapping("/documents/{id}")
    @Operation(operationId = "mobileKnowledge_original", summary = "原版及可办动作")
    public Edition original(@PathVariable UUID id) {
        return docs.detail(id);
    }

    @GetMapping("/help")
    @Operation(operationId = "mobileKnowledge_help", summary = "当前页面帮助")
    public HelpList help(@RequestParam String page) {
        return new HelpList(docs.help(page));
    }

    @GetMapping("/my-reading")
    @Operation(operationId = "mobileKnowledge_assigned", summary = "本人待读")
    public ReadingList assigned() {
        return new ReadingList(reading.mine());
    }

    @PostMapping("/read-campaigns/{id}/actions/{action}")
    @Operation(operationId = "mobileKnowledge_read", summary = "阅读原版与确认")
    public ReadReceipt read(@PathVariable UUID id, @PathVariable String action) {
        return new ReadReceipt(reading.action(id, action));
    }

    @GetMapping("/release-notes/unread")
    @Operation(operationId = "mobileKnowledge_unread", summary = "当前版本说明")
    public HelpList unread() {
        return new HelpList(docs.unread());
    }

    @PostMapping("/release-notes/{id}/actions/mark-read")
    @Operation(operationId = "mobileKnowledge_dismiss", summary = "关闭版本说明")
    public ReadReceipt dismiss(@PathVariable UUID id) {
        return new ReadReceipt(docs.markRead(id));
    }

    @GetMapping("/documents/{id}/media")
    @Operation(operationId = "mobileKnowledge_media", summary = "核权后回读受控原件")
    public SourceMedia media(@PathVariable UUID id) {
        return new SourceMedia(docs.media(id));
    }

    public record HelpList(List<Edition> items) {}

    public record ReadingList(List<Assignment> items) {}

    public record SourceMedia(String value) {}

    public record ReadReceipt(UUID value) {}

    @org.springframework.beans.factory.annotation.Autowired private Drawings drawings;

    @GetMapping("/drawings/{id}")
    @Operation(operationId = "mobileKnowledge_drawing", summary = "现场在线查阅原图版本")
    public Drawings.DrawingEdition drawing(@PathVariable UUID id) {
        return drawings.get(id);
    }

    @GetMapping("/drawings")
    @Operation(operationId = "mobileKnowledge_drawings", summary = "现场按实物或位置反查")
    public List<Drawings.DrawingEdition> drawings(
            @RequestParam(required = false) UUID equipmentId,
            @RequestParam(required = false) UUID locationId) {
        if (equipmentId == null && locationId == null)
            throw new com.plant.eam.common.api.BizException(
                    com.plant.eam.common.CommonErrors.BAD_REQUEST);
        return drawings.list(equipmentId, locationId);
    }

    @GetMapping("/drawings/{id}/media")
    @Operation(operationId = "mobileKnowledge_drawingMedia", summary = "在线读取本版图纸 PDF")
    public SourceMedia drawingMedia(@PathVariable UUID id) {
        return new SourceMedia(drawings.preview(id));
    }
}
