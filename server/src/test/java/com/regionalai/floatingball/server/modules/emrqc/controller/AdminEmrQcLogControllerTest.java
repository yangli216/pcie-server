package com.regionalai.floatingball.server.modules.emrqc.controller;

import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.exception.GlobalExceptionHandler;
import com.regionalai.floatingball.server.modules.auth.bbp.*;
import com.regionalai.floatingball.server.modules.auth.dto.AdminCurrentUser;
import com.regionalai.floatingball.server.modules.emrqc.config.EmrQcProperties;
import com.regionalai.floatingball.server.modules.emrqc.dto.*;
import com.regionalai.floatingball.server.modules.emrqc.mapper.AiEmrQcRecordMapper;
import com.regionalai.floatingball.server.modules.emrqc.service.*;
import com.regionalai.floatingball.server.modules.org.mapper.AiOrgMapper;
import com.regionalai.floatingball.server.modules.region.mapper.AiRegionMapper;
import com.regionalai.floatingball.server.modules.phisemr.service.*;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AdminEmrQcLogControllerTest {
    @AfterEach void clear() { AdminContextHolder.clear(); }
    private MockMvc mvc(EmrQcLogService service) {
        return MockMvcBuilders.standaloneSetup(new AdminEmrQcLogController(service)).setControllerAdvice(new GlobalExceptionHandler()).build();
    }
    @Test void forwardsReadFiltersAndRejectsNonIntegerInputs() throws Exception {
        EmrQcLogService service = mock(EmrQcLogService.class);
        when(service.list(any(), any())).thenReturn(new PageResponse<>(2,20,0,Collections.emptyList()));
        MockMvc mvc = mvc(service);
        mvc.perform(get("/admin/api/emr-qc-logs").param("dateFrom", "2026-11-01").param("dateTo", "2026-11-10").param("scoreMin", "80").param("scoreMax", "100").param("idOrg", "O").param("hisOrgId", "H").param("idRegion", "R").param("current", "2").param("size", "20"))
            .andExpect(status().isOk());
        verify(service).list(isNull(), argThat(q -> q.getCurrent() == 2 && q.getSize() == 20 && q.getScoreMin() == 80 && q.getScoreMax() == 100 && "O".equals(q.getIdOrg()) && "H".equals(q.getHisOrgId()) && "R".equals(q.getIdRegion())));
        for (String value : Arrays.asList("80.5", "invalid", "999999999999999999")) {
            mvc.perform(get("/admin/api/emr-qc-logs").param("scoreMin", value)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("EMR-QC-400"));
        }
        verify(service, times(1)).list(any(), any());
    }
    @Test void actualServiceRejectsUnauthorizedRolesOnAllReadRoutes() throws Exception {
        AiEmrQcRecordMapper records = mock(AiEmrQcRecordMapper.class);
        EmrQcLogService service = new EmrQcLogService(records, mock(AiOrgMapper.class), mock(AiRegionMapper.class), mock(BbpDirectoryService.class), mock(EmrQcAccess.class), new PhisRecordCache(), mock(EmrQcSchemaService.class), new EmrQcProperties(), mock(EmrQcService.class));
        MockMvc mvc = mvc(service);
        for (String role : Arrays.asList("ORG_ANALYST", "UNKNOWN")) {
            AdminCurrentUser user = new AdminCurrentUser(); user.setAuthProvider("BBP"); user.setRoles(Arrays.asList(role)); AdminContextHolder.set(user);
            for (String path : Arrays.asList("", "/options", "/guess")) {
                mvc.perform(get("/admin/api/emr-qc-logs" + path)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH-403"));
            }
        }
        verifyNoInteractions(records);
    }
    @Test void noAnalyzeReviewBatchOrExportRoutesExist() throws Exception {
        EmrQcLogService service = mock(EmrQcLogService.class); MockMvc mvc = mvc(service);
        mvc.perform(post("/admin/api/emr-qc-logs/Q1/analyze")).andExpect(status().isNotFound());
        mvc.perform(put("/admin/api/emr-qc-logs/Q1/review")).andExpect(status().isNotFound());
        mvc.perform(post("/admin/api/emr-qc-logs/tasks"))
            .andExpect(status().isMethodNotAllowed())
            .andExpect(jsonPath("$.code").value("EMR-QC-405"))
            .andExpect(header().string("Allow", "GET,HEAD,OPTIONS"));
        mvc.perform(put("/admin/api/emr-qc-logs")).andExpect(status().isMethodNotAllowed());
        verifyNoInteractions(service);
    }
}
