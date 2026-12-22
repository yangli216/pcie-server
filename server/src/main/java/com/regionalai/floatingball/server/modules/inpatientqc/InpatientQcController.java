package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.common.api.ApiResponse;
import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.util.RequestIdUtils;
import com.regionalai.floatingball.server.modules.inpatientqc.QcAccess.Scope;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.List;

@RestController
@RequestMapping("/admin/api/emr-qc/inpatient")
public class InpatientQcController {
    private final QcAccess access;
    private final QcStandard standard;
    private final QcWorkbench workbench;
    private final QcTasks tasks;
    private final QcExecutionLogs logs;

    public InpatientQcController(QcAccess access, QcStandard standard, QcWorkbench workbench, QcTasks tasks,
                                 QcExecutionLogs logs) {
        this.access = access;
        this.standard = standard;
        this.workbench = workbench;
        this.tasks = tasks;
        this.logs = logs;
    }

    @ModelAttribute
    void noCache(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping("/session")
    public ApiResponse<QcAccess.Session> session(HttpServletRequest request) {
        return ApiResponse.success(access.session(), RequestIdUtils.resolve(request));
    }

    @GetMapping("/standard")
    public ApiResponse<QcStandard.Sheet> standard(HttpServletRequest request) {
        return ApiResponse.success(standard.get(access.require()), RequestIdUtils.resolve(request));
    }

    @GetMapping("/standard/history")
    public ApiResponse<List<QcRevisionStore.Revision>> history(HttpServletRequest request) {
        return ApiResponse.success(standard.history(access.require()), RequestIdUtils.resolve(request));
    }

    @GetMapping("/standard/image")
    public ResponseEntity<ClassPathResource> image() {
        access.require();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
            .body(new ClassPathResource("inpatientqc/zhejiang-2021.jpg"));
    }

    @PostMapping("/standard/preview")
    public ApiResponse<QcWorkbench.Preview> preview(@RequestBody QcStandard.Edit edit, HttpServletRequest request) {
        return ApiResponse.success(workbench.preview(access.require(), edit), RequestIdUtils.resolve(request));
    }

    @PutMapping("/standard")
    public ApiResponse<QcStandard.Sheet> save(@RequestBody QcStandard.Edit edit, HttpServletRequest request) {
        return ApiResponse.success(standard.save(access.editor(), edit), RequestIdUtils.resolve(request));
    }

    @GetMapping("/records")
    public ApiResponse<PageResponse<QcWorkbench.Row>> list(@ModelAttribute QcWorkbench.Filter filter, HttpServletRequest request) {
        return ApiResponse.success(workbench.list(access.require(), filter), RequestIdUtils.resolve(request));
    }

    @GetMapping("/records/{id}")
    public ApiResponse<QcWorkbench.Detail> detail(@PathVariable String id, HttpServletRequest request) {
        return ApiResponse.success(workbench.detail(access.require(), id), RequestIdUtils.resolve(request));
    }

    @GetMapping("/records/{id}/documents/{doc}")
    public ApiResponse<String> document(@PathVariable String id, @PathVariable String doc, HttpServletRequest request) {
        return ApiResponse.success(workbench.body(access.require(), id, doc), RequestIdUtils.resolve(request));
    }

    public static class Analyze {
        public String documentId;
    }

    @PostMapping("/records/{id}/analyze")
    public ApiResponse<QcWorkbench.Detail> analyze(@PathVariable String id, @RequestBody Analyze input, HttpServletRequest request) {
        Scope scope = access.require();
        if (!StringUtils.hasText(input.documentId)) throw new BusinessException("单份质控请选择文书，整次质控请提交任务");
        return ApiResponse.success(workbench.analyze(scope, id, input.documentId, standard.get(scope)),
            RequestIdUtils.resolve(request));
    }

    @PostMapping("/records/{id}/issues/{issueId}/{action:ignore|restore|confirm}")
    public ApiResponse<QcWorkbench.Detail> review(@PathVariable String id, @PathVariable String issueId,
        @PathVariable String action, @RequestBody QcWorkbench.Review input, HttpServletRequest request) {
        return ApiResponse.success(workbench.review(access.require(), id, issueId, action, input), RequestIdUtils.resolve(request));
    }

    public static class Batch {
        public List<String> admissionIds;
    }

    @PostMapping("/tasks")
    public ApiResponse<QcTasks.Task> start(@RequestBody Batch input, HttpServletRequest request) {
        return ApiResponse.success(tasks.start(access.require(), input.admissionIds), RequestIdUtils.resolve(request));
    }

    @GetMapping("/tasks/{taskId}")
    public ApiResponse<QcTasks.Task> task(@PathVariable String taskId, HttpServletRequest request) {
        return ApiResponse.success(tasks.get(access.require(), taskId), RequestIdUtils.resolve(request));
    }

    @GetMapping("/execution-logs")
    public ApiResponse<PageResponse<QcExecutionLogs.Summary>> logs(@ModelAttribute QcExecutionLogs.Filter filter,
                                                                    HttpServletRequest request) {
        return ApiResponse.success(logs.list(access.require(), filter), RequestIdUtils.resolve(request));
    }

    @GetMapping("/execution-logs/{executionId}")
    public ApiResponse<QcExecutionLogs.Detail> execution(@PathVariable String executionId, HttpServletRequest request) {
        return ApiResponse.success(logs.get(access.require(), executionId), RequestIdUtils.resolve(request));
    }
}
