package com.regionalai.floatingball.server.modules.emrqc.controller;

import com.regionalai.floatingball.server.common.api.ApiResponse;
import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.util.RequestIdUtils;
import com.regionalai.floatingball.server.modules.emrqc.dto.*;
import com.regionalai.floatingball.server.modules.emrqc.service.EmrQcLogService;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import org.springframework.web.bind.annotation.*;
import javax.servlet.http.HttpServletRequest;
import org.springframework.validation.BindingResult;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import java.util.List;

@RestController
@RequestMapping("/admin/api/emr-qc-logs")
public class AdminEmrQcLogController {
    private final EmrQcLogService service;
    public AdminEmrQcLogController(EmrQcLogService service) { this.service = service; }

    @GetMapping
    public ApiResponse<PageResponse<EmrQcLogRecordVO>> list(EmrQcLogQuery query, BindingResult binding, HttpServletRequest request) {
        if (binding.hasErrors()) throw new BusinessException("EMR-QC-400", "筛选参数不合法，分数和分页必须为整数");
        return ApiResponse.success(service.list(AdminContextHolder.get(), query), RequestIdUtils.resolve(request));
    }
    @GetMapping("/options")
    public ApiResponse<List<EmrQcLogOrgVO>> options(HttpServletRequest request) {
        return ApiResponse.success(service.options(AdminContextHolder.get()), RequestIdUtils.resolve(request));
    }
    @GetMapping("/{idQcRecord}")
    public ApiResponse<EmrQcDetailVO> detail(@PathVariable String idQcRecord, HttpServletRequest request) {
        return ApiResponse.success(service.detail(AdminContextHolder.get(), idQcRecord, RequestIdUtils.resolve(request)), RequestIdUtils.resolve(request));
    }
}
