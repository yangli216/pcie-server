package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.common.db.DatabaseDialect;
import com.regionalai.floatingball.server.common.exception.GlobalExceptionHandler;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.common.util.AesUtils;
import com.regionalai.floatingball.server.modules.auth.bbp.*;
import com.regionalai.floatingball.server.modules.auth.config.AdminAuthMode;
import com.regionalai.floatingball.server.modules.auth.controller.AdminAuthController;
import com.regionalai.floatingball.server.modules.auth.service.AdminAuthService;
import com.regionalai.floatingball.server.modules.auth.service.AdminTokenService;
import com.regionalai.floatingball.server.security.AdminAuthFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Exercise the actual login, token filter and both workbenches without a real account or PHIS. */
class BbpQcLoginTest {
    private final BbpAdminAccessService grants = mock(BbpAdminAccessService.class);
    private CombinedQcFixture fixture;
    private MockRestServiceServer bbp;
    private MockMvc mvc;
    private ObjectMapper json;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new CombinedQcFixture(true);
        json = fixture.inpatient.json;
        AdminAuthMode mode = fixture.loopback.context.getBean(AdminAuthMode.class);
        BbpHttpClient client = new BbpHttpClient(json, mode, fixture.loopback.context.getBean(OutboundSecurityService.class));
        bbp = MockRestServiceServer.createServer((RestTemplate) ReflectionTestUtils.getField(client, "restTemplate"));
        AdminTokenService tokens = new AdminTokenService(new AesUtils("1234567890abcdef"), json);
        AdminAuthService auth = new AdminAuthService(null, null, null, tokens,
            new DatabaseDialect(DatabaseDialect.Kind.ORACLE), mode, grants);
        BbpSessionRegistry registry = fixture.inpatient.sessions;
        BbpAuthService login = new BbpAuthService(mode, client, registry, auth, grants);
        BbpDirectoryService directory = new BbpDirectoryService(mode, registry, client, new BbpAdminScope());
        List<Object> controllers = new ArrayList<>(Arrays.asList(fixture.outpatientControllers));
        controllers.add(new AdminAuthController(auth, login, directory));
        controllers.add(fixture.loopback.controller());
        mvc = MockMvcBuilders.standaloneSetup(controllers.toArray())
            .setControllerAdvice(new GlobalExceptionHandler())
            .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
            .addFilters(new AdminAuthFilter(tokens, json, new BbpStatisticsScope(), mode)).build();
    }

    @AfterEach
    void close() {
        if (fixture != null) fixture.close();
        if (bbp != null) bbp.verify();
    }

    private void expectLogin() {
        expectLogin("Z");
    }

    private void expectLogin(String authorization) {
        String base = fixture.loopback.context.getBean(AdminAuthMode.class).normalizeBaseUrl();
        ObjectNode role = json.createObjectNode().put("tenantId", "SIM-TENANT").put("orgId", "SIM-ORG")
            .put("orgCd", "SIM-HIS").put("userId", "SIM-USER").put("loginName", "demo").put("active", true)
            .put("roleName", "门诊医生").put("roleId", "SIM-ROLE").put("id", "Z").put("deptName", "模拟科室");
        ObjectNode result = json.createObjectNode().put("code", 200);
        result.putArray("body").add(role.deepCopy().put("id", "A").put("roleId", "SIM-IP").put("roleName", "住院医生")).add(role);
        bbp.expect(requestTo(base + "/logon/myRoles")).andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess(result.toString(), MediaType.APPLICATION_JSON));
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.SET_COOKIE, "tk=synthetic; HttpOnly");
        bbp.expect(requestTo(base + "/logon/myApps?urt=" + authorization + "&deep=3&platform=256&login=0&urtDept="))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("{\"code\":200}", MediaType.APPLICATION_JSON).headers(headers));
    }

    private String login(String... roles) throws Exception {
        return loginWithRole("SIM-ROLE", roles);
    }

    private String loginWithRole(String businessRole, String... roles) throws Exception {
        when(grants.findActiveRoleCodes(any())).thenReturn(Arrays.asList(roles));
        byte[] response = mvc.perform(post("/admin/api/auth/bbp/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"demo\",\"password\":\"example\",\"tenantId\":\"SIM-TENANT\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.user.bbpRoleId").value(businessRole))
            .andExpect(jsonPath("$.data.user.idOrg").value("SIM-ORG"))
            .andReturn().getResponse().getContentAsByteArray();
        JsonNode data = json.readTree(response).path("data");
        assertFalse(data.toString().contains("tk=synthetic"));
        return "Bearer " + data.get("token").asText();
    }

    @Test
    void orgAdminCanUseBothWorkbenchesWithOriginalSessionOnly() throws Exception {
        expectLogin();
        expectLogin();
        String first = login("ORG_ADMIN");
        mvc.perform(get("/admin/api/emr-qc/session").header("Authorization", first))
            .andExpect(jsonPath("$.data.available").value(true))
            .andExpect(jsonPath("$.data.deptName").value("模拟科室"))
            .andExpect(jsonPath("$.data.roleName").value("门诊医生"));
        mvc.perform(get("/admin/api/emr-qc/records").header("Authorization", first))
            .andExpect(jsonPath("$.data.records[0].idMedrecdoc").value("OP-SIM"));
        mvc.perform(get("/admin/api/emr-qc/inpatient/records/STAY-10001/documents/STAY-10001-0").header("Authorization", first))
            .andExpect(status().isOk());
        assertTrue(fixture.loopback.reads.containsAll(Arrays.asList("queryHosVisitHistory", "getLookMedList", "getMedContentLook")));
        assertNull(fixture.loopback.protocolFailure);
        mvc.perform(post("/admin/api/auth/logout").header("Authorization", first)).andExpect(status().isOk());
        String second = login("ORG_ADMIN");
        mvc.perform(get("/admin/api/emr-qc/session").header("Authorization", first))
            .andExpect(jsonPath("$.data.unavailableCode").value("EMR-PHIS-SESSION"));
        mvc.perform(get("/admin/api/emr-qc/inpatient/session").header("Authorization", first))
            .andExpect(status().isConflict());
        mvc.perform(get("/admin/api/emr-qc/inpatient/session").header("Authorization", second))
            .andExpect(jsonPath("$.data.enabled").value(true));
    }

    @Test
    void oneIdentityCanUseEitherOrBothWorkbenchesAfterSigningInAgain() throws Exception {
        expectLogin("A");
        expectLogin();
        expectLogin();
        String root = "/admin/api/emr-qc/inpatient";
        String inpatient = loginWithRole("SIM-IP", "INPATIENT_QC_REVIEWER");
        mvc.perform(get(root + "/session").header("Authorization", inpatient))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(true))
            .andExpect(jsonPath("$.data.canEdit").value(false));
        mvc.perform(get(root + "/records/STAY-10001/documents/STAY-10001-0").header("Authorization", inpatient))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").isString());
        mvc.perform(get(root + "/execution-logs").header("Authorization", inpatient))
            .andExpect(status().isOk());
        mvc.perform(get(root + "/standard").header("Authorization", inpatient))
            .andExpect(status().isOk());
        for (String path : Arrays.asList("emr-qc/session", "emr-qc/records", "emr-qc-logs/options",
                "bbp/admin-access", "analytics/summary", "ai-user-permissions", "users")) {
            mvc.perform(get("/admin/api/" + path).header("Authorization", inpatient))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH-403"));
        }
        mvc.perform(post("/admin/api/auth/logout").header("Authorization", inpatient)).andExpect(status().isOk());

        String both = login("INPATIENT_QC_REVIEWER", "EMR_QC_REVIEWER");
        mvc.perform(get("/admin/api/emr-qc/records").header("Authorization", both))
            .andExpect(jsonPath("$.data.records[0].idMedrecdoc").value("OP-SIM"));
        mvc.perform(get("/admin/api/emr-qc-logs/options").header("Authorization", both)).andExpect(status().isOk());
        mvc.perform(get(root + "/records/STAY-10001/documents/STAY-10001-0").header("Authorization", both))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").isString());
        mvc.perform(put(root + "/standard").header("Authorization", both)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        mvc.perform(get("/admin/api/bbp/admin-access").header("Authorization", both)).andExpect(status().isForbidden());
        mvc.perform(post("/admin/api/auth/logout").header("Authorization", both)).andExpect(status().isOk());

        String outpatient = login("EMR_QC_REVIEWER");
        mvc.perform(get(root + "/records").header("Authorization", outpatient)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/api/emr-qc/records").header("Authorization", outpatient))
            .andExpect(jsonPath("$.data.records[0].idMedrecdoc").value("OP-SIM"));
        assertNull(fixture.loopback.protocolFailure);
    }

    @Test
    void reviewerCanQueryOutpatientRecordsAndLogsOnly() throws Exception {
        expectLogin();
        String token = login("EMR_QC_REVIEWER");
        mvc.perform(get("/admin/api/emr-qc/records").header("Authorization", token))
            .andExpect(jsonPath("$.data.records[0].idMedrecdoc").value("OP-SIM"));
        mvc.perform(get("/admin/api/emr-qc-logs/options").header("Authorization", token))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("0"));
        mvc.perform(get("/admin/api/emr-qc/inpatient/session").header("Authorization", token))
            .andExpect(status().isForbidden());
        assertTrue(fixture.loopback.reads.isEmpty());
    }
}
