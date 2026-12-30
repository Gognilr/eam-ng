package com.plant.eam.knowledge.web;

import com.plant.eam.knowledge.api.QuestionBankApi.Item;
import com.plant.eam.knowledge.api.ReadCampaignApi.Start;
import com.plant.eam.knowledge.app.*;
import com.plant.eam.knowledge.app.ControlledLibrary.*;
import com.plant.eam.knowledge.app.ReadingCampaigns.*;
import com.plant.eam.knowledge.app.TrainingLibrary.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "knowledge")
@RequestMapping("/api/v1/knowledge")
@PreAuthorize("isAuthenticated()")
public class LibraryController {
    private final ControlledLibrary docs;
    private final ReadingCampaigns reading;
    private final TrainingLibrary training;

    public LibraryController(
            ControlledLibrary docs, ReadingCampaigns reading, TrainingLibrary training) {
        this.docs = docs;
        this.reading = reading;
        this.training = training;
    }

    @GetMapping("/documents/{id}")
    @Operation(operationId = "knowledge_original", summary = "原版及可办动作")
    public Edition original(@PathVariable UUID id) {
        return docs.detail(id);
    }

    @GetMapping("/help")
    @Operation(operationId = "knowledge_help", summary = "当前页面帮助")
    public List<Edition> help(@RequestParam String page) {
        return docs.help(page);
    }

    @GetMapping("/my-reading")
    @Operation(operationId = "knowledge_assigned", summary = "本人待读")
    public List<Assignment> assigned() {
        return reading.mine();
    }

    @PostMapping("/read-campaigns/{id}/actions/{action}")
    @Operation(operationId = "knowledge_read", summary = "阅读原版与确认")
    public UUID read(@PathVariable UUID id, @PathVariable String action) {
        return reading.action(id, action);
    }

    @GetMapping("/release-notes/unread")
    @Operation(operationId = "knowledge_unread", summary = "当前版本说明")
    public List<Edition> unread() {
        return docs.unread();
    }

    @PostMapping("/release-notes/{id}/actions/mark-read")
    @Operation(operationId = "knowledge_dismiss", summary = "关闭版本说明")
    public UUID dismiss(@PathVariable UUID id) {
        return docs.markRead(id);
    }

    @GetMapping("/categories")
    @Operation(operationId = "knowledge_categories", summary = "分类树")
    public List<Category> categories() {
        return docs.categories();
    }

    @PostMapping("/categories")
    @Operation(operationId = "knowledge_addCategory", summary = "新增分类")
    @PreAuthorize("hasAuthority('knowledge:config:edit')")
    public UUID addCategory(@Valid @RequestBody Category input) {
        return docs.category(input);
    }

    @GetMapping("/documents")
    @Operation(operationId = "knowledge_documents", summary = "资料与原版")
    public List<Edition> documents(
            @RequestParam(required = false) String number,
            @RequestParam(required = false) UUID equipmentId) {
        return docs.documents(number, equipmentId);
    }

    @PostMapping("/documents")
    @Operation(operationId = "knowledge_draft", summary = "新建不可变原稿")
    @PreAuthorize("hasAuthority('knowledge:doc:edit')")
    public Edition draft(@Valid @RequestBody Draft input) {
        return docs.create(input);
    }

    @PostMapping("/documents/{id}/actions/{action}")
    @Operation(operationId = "knowledge_submit", summary = "送审、复核或废止")
    @PreAuthorize("hasAuthority('knowledge:doc:edit')")
    public Edition submit(
            @PathVariable UUID id, @PathVariable String action, @Valid @RequestBody Change input) {
        return docs.transition(id, action, input);
    }

    @GetMapping("/regulations")
    @Operation(operationId = "knowledge_regulations", summary = "法规标准")
    public List<Regulation> regulations() {
        return docs.regulations();
    }

    @PostMapping("/regulations")
    @Operation(operationId = "knowledge_addRegulation", summary = "登记标准")
    @PreAuthorize("hasAuthority('knowledge:regulation:edit')")
    public UUID addRegulation(@Valid @RequestBody Statute input) {
        return docs.regulation(input);
    }

    @PostMapping("/regulations/{id}/actions/{action}")
    @Operation(operationId = "knowledge_replace", summary = "替代或废止")
    @PreAuthorize("hasAuthority('knowledge:regulation:edit')")
    public UUID replace(
            @PathVariable UUID id, @PathVariable String action, @Valid @RequestBody Change input) {
        return docs.replace(id, action, input);
    }

    @PostMapping("/help-topics")
    @Operation(operationId = "knowledge_bind", summary = "绑定已发布帮助")
    @PreAuthorize("hasAuthority('knowledge:help:edit')")
    public UUID bind(@Valid @RequestBody Binding input) {
        return docs.bind(input);
    }

    @GetMapping("/read-campaigns")
    @Operation(operationId = "knowledge_statistics", summary = "本人发起的宣贯统计")
    @PreAuthorize("hasAuthority('knowledge:read:manage')")
    public List<Progress> statistics() {
        return reading.statistics();
    }

    @PostMapping("/read-campaigns")
    @Operation(operationId = "knowledge_campaign", summary = "发起宣贯")
    @PreAuthorize("hasAuthority('knowledge:read:manage')")
    public UUID campaign(@Valid @RequestBody Start input) {
        return reading.start(input);
    }

    @GetMapping("/questions")
    @Operation(operationId = "knowledge_questions", summary = "按类别查看试题")
    @PreAuthorize("hasAuthority('knowledge:question:edit')")
    public List<Item> questions(@RequestParam String category) {
        return training.questions(category);
    }

    @PostMapping("/questions")
    @Operation(operationId = "knowledge_question", summary = "编制试题")
    @PreAuthorize("hasAuthority('knowledge:question:edit')")
    public UUID question(@Valid @RequestBody QuestionInput input) {
        return training.add(input);
    }

    @PostMapping("/questions/batch")
    @Operation(operationId = "knowledge_question_batch", summary = "同一批次编题")
    @PreAuthorize("hasAuthority('knowledge:question:edit')")
    public List<UUID> batch(@Valid @RequestBody QuestionBatch input) {
        return training.importQuestions(input);
    }

    @PutMapping("/questions/{id}")
    @Operation(operationId = "knowledge_question_update", summary = "换题并保留原卷")
    @PreAuthorize("hasAuthority('knowledge:question:edit')")
    public UUID replace(@PathVariable UUID id, @Valid @RequestBody QuestionInput input) {
        return training.replace(id, input);
    }

    @PostMapping("/questions/{id}/actions/disable")
    @Operation(operationId = "knowledge_question_disable", summary = "停止抽取原题")
    @PreAuthorize("hasAuthority('knowledge:question:edit')")
    public UUID disable(@PathVariable UUID id) {
        return training.disable(id);
    }

    @GetMapping("/internal-trainings")
    @Operation(operationId = "knowledge_history", summary = "内部培训履历")
    @PreAuthorize("hasAuthority('knowledge:training:edit')")
    public List<Training> history(@RequestParam UUID personId) {
        return training.history(personId);
    }

    @PostMapping("/internal-trainings")
    @Operation(operationId = "knowledge_register", summary = "登记内部培训")
    @PreAuthorize("hasAuthority('knowledge:training:edit')")
    public UUID register(@Valid @RequestBody Training input) {
        return training.register(input);
    }
}
