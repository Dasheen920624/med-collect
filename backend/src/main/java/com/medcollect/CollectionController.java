package com.medcollect;

import static com.medcollect.Records.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
@Validated
class CollectionController {
    private final Store store;
    private final CollectionService collection;
    private final MaterialService materials;
    private final MaterialMerge merges;
    private final ModelService model;
    private final CdssClient cdss;
    private final AppSettings settings;
    private final Classifications classifications;
    private final KnowledgeWorkflow knowledge;
    private final MaterialRemoval removal;
    private final ParseJobs parses;

    CollectionController(Store store, CollectionService collection, MaterialService materials, MaterialMerge merges,
                         ModelService model, CdssClient cdss, AppSettings settings,
                         Classifications classifications, KnowledgeWorkflow knowledge, MaterialRemoval removal, ParseJobs parses) {
        this.store = store;
        this.collection = collection;
        this.materials = materials;
        this.merges = merges;
        this.model = model;
        this.cdss = cdss;
        this.settings = settings;
        this.classifications = classifications;
        this.knowledge = knowledge;
        this.removal = removal;
        this.parses = parses;
    }

    @GetMapping("/csrf")
    Map<String, String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }

    @GetMapping("/session")
    Map<String, Object> session(Authentication authentication) {
        return Map.of("username", authentication.getName(),
                "admin", authentication.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN")),
                "webSearch", !Support.trim(settings.searxUrl()).isBlank(), "cdssConfigured", cdss.configured(),
                "cdssSync", cdss.writeEnabled(),
                "businessOriginalFormats", DocumentReader.BUSINESS_FORMATS,
                "businessOriginalBytes", DocumentReader.MAX_UPLOAD_BYTES,
                "uploadLimits", Map.of("fileBytes", DocumentReader.MAX_UPLOAD_BYTES,
                        "pdfBytes", DocumentReader.MAX_UPLOAD_BYTES, "otherBytes", DocumentReader.MAX_UPLOAD_BYTES));
    }

    @GetMapping("/dashboard")
    Dashboard dashboard(@RequestParam(required = false) String subjectId) { return store.dashboard(subjectId); }

    @GetMapping("/sources")
    List<CollectionService.SourceRow> sources(@RequestParam(defaultValue="false") boolean archived) { return collection.sources(archived); }

    @GetMapping("/sources/page")
    Page<CollectionService.SourceRow> sourcePage(@RequestParam(defaultValue="") @Size(max=400) String query,
            @RequestParam(defaultValue="false") boolean archived,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return collection.sourcePage(query,archived,page,size);
    }

    @GetMapping("/sources/choices")
    List<CollectionService.SourceChoice> sourceChoices() { return collection.sourceChoices(); }

    @GetMapping("/sources/{id}")
    Map<String, Object> source(@PathVariable String id,
                               @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "100") int size) {
        return Map.of("source", collection.sourceDetails(id), "tasks", collection.tasks(null, null, id, null, null, null, null, null, page, size),
                "events", store.events("SOURCE", id));
    }

    @GetMapping("/sources/events")
    Page<Event> sourceEvents(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return store.page("e.*", "FROM mc_event e WHERE e.entity_type = 'SOURCE'", "e.occurred_at DESC, e.id DESC",
                Map.of(), page, size, Event.class);
    }

    @PostMapping("/sources")
    Source addSource(@Valid @RequestBody SourceInput input, Principal actor) {
        return collection.saveSource(null, input, actor.getName());
    }

    @PutMapping("/sources/{id}")
    Source updateSource(@PathVariable String id, @Valid @RequestBody SourceInput input, Principal actor) {
        return collection.saveSource(id, input, actor.getName());
    }

    record SourceState(@jakarta.validation.constraints.NotNull Boolean enabled) {}

    @PutMapping("/sources/{id}/state")
    void sourceState(@PathVariable String id, @Valid @RequestBody SourceState state, Principal actor) {
        collection.enableSource(id, state.enabled(), actor.getName());
    }

    @PostMapping("/sources/{id}/archive")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void archiveSource(@PathVariable String id, Principal actor) {
        collection.archiveSource(id,actor.getName());
    }

    @DeleteMapping("/sources/{id}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void removeSource(@PathVariable String id, Principal actor) {
        collection.removeSource(id,actor.getName());
    }

    @GetMapping("/tasks")
    Page<TaskSummary> tasks(@RequestParam(defaultValue = "") @Size(max = 400) String query,
                     @RequestParam(required = false) Mode mode, @RequestParam(required = false) String sourceId,
                     @RequestParam(required = false) Boolean enabled, @RequestParam(required = false) String state,
                     @RequestParam(required = false) Long fromTime, @RequestParam(required = false) Long untilTime,
                     @RequestParam(required = false) String subjectId, @RequestParam(defaultValue = "1") int page,
                     @RequestParam(defaultValue = "20") int size) {
        return collection.tasks(query, mode, sourceId, enabled, state, fromTime, untilTime, subjectId, page, size);
    }

    @GetMapping("/tasks/{id}")
    Map<String, Object> task(@PathVariable String id) {
        Task task = store.task(id);
        var sourceIds = collection.taskSourceIds(id);
        var runs = collection.runs(id, 1, 30).rows();
        var latestResults = runs.isEmpty() ? List.<RunResult>of() : collection.results(runs.getFirst().id()).stream().limit(8).toList();
        return Map.of("task", task, "runs", runs, "latestResults", latestResults, "events", store.events("TASK", id),
                "sourceIds", sourceIds, "sources", collection.linkedSources(task,sourceIds), "urls", collection.taskUrls(id),
                "materialTypeIds",collection.materialTypes(id));
    }

    @PostMapping("/tasks")
    Task addTask(@Valid @RequestBody TaskInput input, Principal actor) {
        return collection.saveTask(null, input, actor.getName());
    }

    record TargetCheck(@Size(max=1000) String url, @Size(max=36) String sourceId, @NotNull CaptureMode captureMode) {}

    @PostMapping("/tasks/check-target")
    Map<String, String> checkTarget(@Valid @RequestBody TargetCheck input) {
        return Map.of("message", collection.checkTarget(input.url(), input.sourceId(), input.captureMode()));
    }

    @PutMapping("/tasks/{id}")
    Task updateTask(@PathVariable String id, @Valid @RequestBody TaskInput input, Principal actor) {
        return collection.saveTask(id, input, actor.getName());
    }

    @PostMapping("/tasks/{id}/runs")
    Run start(@PathVariable String id, Principal actor) { return collection.start(id, actor.getName()); }

    @GetMapping("/runs")
    Page<Run> runs(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return collection.runs(null, page, size);
    }

    @GetMapping("/runs/{id}")
    Map<String, Object> run(@PathVariable String id) {
        Run run = store.run(id);
        return Map.of("run", run, "task", store.task(run.taskId()), "results", collection.results(id));
    }

    @PostMapping("/runs/{id}/capture")
    Run captureResults(@PathVariable String id, @Valid @RequestBody CandidateSelection input, Principal actor) {
        return collection.captureResults(id, input, actor.getName());
    }

    @PostMapping("/plans/suggest")
    List<ModelService.Suggestion> plan(@Valid @RequestBody ModelService.Plan input) {
        return model.plan(input.instruction());
    }

    @GetMapping("/materials")
    Page<MaterialService.LibraryRow> materials(@RequestParam(defaultValue = "") @Size(max = 400) String query,
                                 @RequestParam(required = false) MaterialStatus status,
                                 @RequestParam(required = false) @Size(max = 12) String format,
                                 @RequestParam(required = false) @Size(max = 36) String classId,
                                 @RequestParam(defaultValue = "false") boolean originalsOnly,
                                 @RequestParam(required = false) String subjectId, @RequestParam(required = false) String domainId,
                                 @RequestParam(required = false) String materialTypeId, @RequestParam(required = false) Mode acquireMode,
                                 @RequestParam(required = false) Boolean parsed, @RequestParam(required = false) String parseState, @RequestParam(required = false) Long fromTime,
                                 @RequestParam(required = false) Long untilTime,
                                 @RequestParam(required = false) @Size(max=36) String runId,
                                 @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return materials.list(query, status, format, classId, originalsOnly, subjectId, domainId, materialTypeId,
                acquireMode, parsed, parseState, fromTime, untilTime, runId, page, size);
    }

    @GetMapping("/materials/choices")
    Page<MaterialService.Choice> materialChoices(@RequestParam(defaultValue="") @Size(max=400) String query,
            @RequestParam(required=false) String subjectId, @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="50") int size) {
        return materials.choices(query,subjectId,page,size);
    }

    @GetMapping("/materials/{id}")
    Map<String, Object> material(@PathVariable String id) {
        var material = store.material(id);
        String parseState = materials.parseState(id);
        return Map.of("material", detail(material), "runs", materials.runs(id), "parseState", parseState, "parseJobs", parses.list(id),
                "events", store.events("MATERIAL", id), "classificationIds", classifications.materialClasses(id), "relatedOriginals", materials.relatedOriginals(id),
                "knowledge", knowledge.forMaterial(id, material.archivedAt() != null), "removal", removal.options(material, "RUNNING".equals(parseState)));
    }

    @PostMapping(value = "/materials/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    Registration upload(@RequestParam MultipartFile file, @RequestParam(required = false) @Size(max = 400) String title,
                        @RequestParam(required = false) @Size(max = 1000) String sourceUrl,
                        @RequestParam(required = false) String taskId, @RequestParam(required = false) @Size(max=36) String materialTypeId, Principal actor) throws IOException {
        return collection.upload(file, title, sourceUrl, taskId, materialTypeId, actor.getName());
    }

    @GetMapping("/materials/{id}/original")
    ResponseEntity<Resource> original(@PathVariable String id, @RequestParam(defaultValue = "false") boolean preview) throws IOException {
        Material material = store.material(id);
        if (preview && !material.pdf() && !material.image() && !"METADATA".equals(material.formatCode())) {
            String text = store.extractedText(material);
            String previewText = material.title() + "\n\n" + (Support.trim(text).isEmpty()
                    ? "暂无可阅读的提取文本，请下载原件查看。" : "原件文字预览。可下载原件查看全文与排版。\n\n" + text);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                    .header("X-Content-Type-Options", "nosniff")
                    .header("X-Frame-Options", "DENY")
                    .body(new ByteArrayResource(previewText.getBytes(StandardCharsets.UTF_8)));
        }
        var path = store.readableOriginal(material);
        boolean inline = preview && (material.pdf() || (material.image() && DocumentReader.imagePreview(path, material.formatCode())));
        var disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(store.displayFileName(material), StandardCharsets.UTF_8).build();
        var file = new FileSystemResource(path);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(inline ? MediaType.parseMediaType(material.mimeType()) : MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Frame-Options", inline ? "SAMEORIGIN" : "DENY")
                .body(file);
    }

    @PostMapping("/materials/{id}/decision")
    MaterialDetail materialDecision(@PathVariable String id, @Valid @RequestBody MaterialDecision input, Principal actor) {
        return materials.decide(id, input, actor.getName());
    }

    @PutMapping("/materials/{id}/metadata")
    MaterialDetail editMaterial(@PathVariable String id, @Valid @RequestBody MaterialService.Edit input, Principal actor) {
        return materials.edit(id, input, actor.getName());
    }

    @PutMapping("/materials/{id}/provenance")
    MaterialDetail provenance(@PathVariable String id, @Valid @RequestBody MaterialService.Provenance input, Principal actor) {
        return materials.verifyProvenance(id,input,actor.getName());
    }

    record Remove(@jakarta.validation.constraints.Positive int revision,
                  @jakarta.validation.constraints.NotBlank @Size(max=400) String reason) {}

    @DeleteMapping("/materials/{id}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void remove(@PathVariable String id, @Valid @RequestBody Remove input, Principal actor) {
        removal.remove(id,input.revision(),input.reason(),actor.getName());
    }

    @PostMapping("/materials/{id}/archive")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void archive(@PathVariable String id, @Valid @RequestBody Remove input, Principal actor) {
        removal.archive(id,input.revision(),input.reason(),actor.getName());
    }

    @PostMapping("/materials/batch-archive")
    List<MaterialRemoval.ArchiveOutcome> archiveBatch(@Valid @RequestBody MaterialRemoval.ArchiveBatch input, Principal actor) {
        return removal.archiveBatch(input, actor.getName());
    }

    @PostMapping("/materials/{id}/merge")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    void merge(@PathVariable String id, @Valid @RequestBody MaterialMerge.Request input, Principal actor) {
        merges.merge(id,input,actor.getName());
    }

    private MaterialDetail detail(Material material) { return new MaterialDetail(material, store.extractedText(material), store.displayFileName(material)); }
}
