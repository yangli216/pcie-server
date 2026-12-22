package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;

import static com.regionalai.floatingball.server.modules.inpatientqc.InpatientQcFixture.ROOT;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CombinedQcTest {
    private static final String OP = "/admin/api/emr-qc";
    private static final String DOC = OP + "/records/OP-SIM";
    private static final String LOG = OP + "-logs";

    @Test
    void oneLoginTwoWorkbenchesSeparateResultsAndReadOnlyLog() throws Exception {
        try (CombinedQcFixture f = new CombinedQcFixture()) {
            AdminContextHolder.set(f.inpatient.user);
            MockMvc mvc = f.mvc;
            mvc.perform(get(OP + "/session")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.available").value(true))
                .andExpect(jsonPath("$.data.ruleVersion").value("emr-qc-rules-v16"));
            mvc.perform(get(ROOT + "/session")).andExpect(jsonPath("$.data.simulation").value(true));
            mvc.perform(get(OP + "/records")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].idMedrecdoc").value("OP-SIM"));
            mvc.perform(get(ROOT + "/records/SIM-101")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result").doesNotExist());
            mvc.perform(get(DOC)).andExpect(status().isOk()).andExpect(jsonPath("$.data.qc").doesNotExist());
            mvc.perform(get(OP + "/records/SIM-101")).andExpect(status().isNotFound());
            mvc.perform(get(ROOT + "/records/OP-SIM")).andExpect(status().is4xxClientError());
            verifyNoInteractions(f.ai);

            mvc.perform(post(ROOT + "/records/SIM-101/analyze").contentType("application/json")
                .content("{\"documentId\":\"A\"}")).andExpect(jsonPath("$.data.result.deductions").value(0.5));
            verifyNoInteractions(f.ai);
            byte[] response = mvc.perform(post(DOC + "/analyze")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.resultSource").value("ai"))
                .andExpect(jsonPath("$.data.dimensions.length()").value(9))
                .andReturn().getResponse().getContentAsByteArray();
            JsonNode analysis = f.inpatient.json.readTree(response).path("data");
            ObjectNode review = f.inpatient.json.createObjectNode().put("reason", "模拟复核")
                .put("baseAnalysisId", analysis.path("analysisId").asText());
            review.set("dimensions", analysis.path("dimensions"));
            review.set("findings", analysis.path("findings"));
            mvc.perform(put(DOC + "/review").contentType("application/json").content(review.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.resultSource").value("manual"));
            mvc.perform(get(LOG + "/QC-SIM")).andExpect(status().isNotFound());
            mvc.perform(get(LOG)).andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
            mvc.perform(get(LOG + "/QC-SIM")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.qc.resultSource").value("manual"));
            mvc.perform(get(ROOT + "/records/SIM-101")).andExpect(jsonPath("$.data.result.deductions").value(0.5));
            verify(f.ai).analyze(any(), anyString());
        }
    }

    @Test
    void featureAndSessionBoundariesDoNotFallBackToAnotherScope() throws Exception {
        try (CombinedQcFixture f = new CombinedQcFixture()) {
            AdminContextHolder.set(f.inpatient.user);
            f.properties.setEnabled(false);
            f.mvc.perform(get(OP + "/session")).andExpect(jsonPath("$.data.enabled").value(false));
            f.mvc.perform(get(OP + "/records")).andExpect(status().isServiceUnavailable());
            f.mvc.perform(get(ROOT + "/records")).andExpect(status().isOk());
            f.properties.setEnabled(true);
            f.inpatient.user.setBbpTenantId("OTHER");
            f.mvc.perform(get(OP + "/records")).andExpect(status().isForbidden());
            f.mvc.perform(get(LOG)).andExpect(status().isForbidden());
            f.mvc.perform(get(ROOT + "/records")).andExpect(status().isForbidden());
            f.inpatient.user.setBbpTenantId("SIM-TENANT");
            f.inpatient.user.setBbpOrgId("OTHER");
            f.inpatient.user.setIdOrg("OTHER");
            f.mvc.perform(get(OP + "/records")).andExpect(status().isForbidden());
            verifyNoInteractions(f.ai);
        }
    }
}
