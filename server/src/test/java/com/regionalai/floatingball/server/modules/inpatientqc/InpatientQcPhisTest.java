package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.api.PageResponse;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ConflictException;
import com.regionalai.floatingball.server.common.exception.ForbiddenException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityProperties;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpCookieJar;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpSessionRegistry;
import com.regionalai.floatingball.server.modules.auth.config.AdminAuthMode;
import com.regionalai.floatingball.server.modules.auth.config.AdminSecurityProperties;
import com.regionalai.floatingball.server.modules.auth.dto.BbpRoleView;
import com.regionalai.floatingball.server.modules.inpatientqc.QcAccess.Scope;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Admission;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Document;
import com.regionalai.floatingball.server.modules.phisemr.service.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDate;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class InpatientQcPhisTest {
    private static final String ROOT = "http://127.0.0.1:8080/phis/api/";
    private static final String HISTORY = ROOT + "phis.aiAdapterService/queryHosVisitHistory";
    private static final String DIRECTORY = ROOT + "phis.aiAdapterService/getLookMedList";
    private static final String PREVIEW = ROOT + "phis.aiAdapterService/getMedContentLook";
    private final ObjectMapper json = new ObjectMapper();
    private final BbpSessionRegistry registry = new BbpSessionRegistry();
    private final BbpCookieJar cookies = new BbpCookieJar();
    private final BbpRoleView role = new BbpRoleView();
    private final Scope scope = new Scope("T", "ORG", "USER", "SID", "ROLE", true);
    private MockRestServiceServer http;
    private PhisQcSource source;
    private AdminAuthMode mode;

    @BeforeEach
    void setup() {
        AdminSecurityProperties security = new AdminSecurityProperties();
        security.getAuth().setMode("bbp");
        security.getAuth().getBbp().setBaseUrl("http://127.0.0.1:8080/phis");
        mode = new AdminAuthMode(security);
        OutboundSecurityProperties outbound = new OutboundSecurityProperties();
        outbound.setAllowAllHosts(true);
        outbound.setAllowPrivateNetwork(true);
        PhisHttpTransport transport = new PhisHttpTransport(json, mode, new OutboundSecurityService(outbound));
        http = MockRestServiceServer.createServer((RestTemplate) ReflectionTestUtils.getField(transport, "restTemplate"));
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.SET_COOKIE, "tk=mock; HttpOnly");
        cookies.capture(headers);
        role.setTenantId("T");
        role.setOrgId("ORG");
        role.setOrgCode("HIS");
        role.setUserId("USER");
        role.setRoleId("ROLE");
        registry.register("SID", "T", cookies, System.currentTimeMillis() + 60000, role);
        PhisEmrClient client = new PhisEmrClient(json, transport, new PhisContentNormalizer(json));
        source = new PhisQcSource(client, new PhisSessionScope(mode, registry));
    }

    @AfterEach
    void verify() { http.verify(); }

    private ObjectNode stay(String id) {
        return json.createObjectNode().put("idAdsn", id).put("idPi", "P").put("naPi", "模拟人")
            .put("cdHos", "same-no").put("dtInHos", "2026-12-01 12:00:00").put("sdAdsnStatus", "9");
    }

    private ObjectNode row(String admission, String doc) {
        return json.createObjectNode().put("idHospital", admission).put("idOrg", "HIS").put("idTet", "T")
            .put("idPatient", "P").put("idApp", "41").put("idMedrecdoc", doc).put("naMed", "入院记录")
            .put("titleTime", "2026-12-01 15:00:00").put("fgCheck", "1");
    }

    private ObjectNode page(int total, ObjectNode... rows) {
        ObjectNode page = json.createObjectNode().put("total", total);
        ArrayNode items = page.putArray("items");
        for (ObjectNode row : rows) items.add(row);
        return page;
    }

    private void expect(String url, ObjectNode param, JsonNode response) {
        http.expect(requestTo(url)).andExpect(method(HttpMethod.POST)).andExpect(header("Cookie", "tk=mock"))
            .andExpect(content().json(json.createArrayNode().add(param).toString(), true))
            .andRespond(withSuccess(response.toString(), MediaType.APPLICATION_JSON));
    }

    private void history(String id, ObjectNode... items) {
        ObjectNode condition = json.createObjectNode().put("start", 0).put("limit", 1);
        condition.putObject("params").put("idAdsn", id);
        expect(HISTORY, condition, json.createObjectNode().put("code", 200).set("body", page(items.length, items)));
    }

    private void directory(String id, ObjectNode... docs) {
        history(id, stay(id));
        ObjectNode param = json.createObjectNode().put("idApp", "41").put("idHospital", id).put("idTet", "T");
        ObjectNode response = json.createObjectNode().put("code", 200);
        ArrayNode rows = response.putObject("body").put("code", "200").putArray("data");
        for (ObjectNode row : docs) rows.add(row);
        expect(DIRECTORY, param, response);
    }

    private void preview(String id, ObjectNode data) {
        ObjectNode param = json.createObjectNode().put("idApp", "41").put("idMedrecdoc", id)
            .put("idTet", "T").put("courseShow", "0");
        expect(PREVIEW, param, json.createObjectNode().put("code", 200).set("data", data));
    }

    @Test
    void historyIsPagedByAdmissionNotByPatientOrDocumentAndUsesOnlySupportedFilters() {
        ObjectNode query = json.createObjectNode().put("start", 2).put("limit", 2);
        query.putObject("params").put("naPi", "模拟").put("cdHos", "same-no").putArray("dtInHos")
            .add("2026-12-01 00:00:00").add("2026-12-03 23:59:59");
        expect(HISTORY, query, page(5, stay("A"), stay("B").put("sdAdsnStatus", "1")));
        PageResponse<Admission> result = source.page(scope, new QcSource.Search(LocalDate.of(2026,12,1),
            LocalDate.of(2026,12,3), " 模拟 ", "same-no", 2, 2));
        assertEquals(5, result.getTotal());
        assertEquals("A", result.getRecords().get(0).getAdmissionId());
        assertEquals("已出院", result.getRecords().get(0).getStage());
        assertEquals("B", result.getRecords().get(1).getAdmissionId());
        assertEquals("在院", result.getRecords().get(1).getStage());
        assertFalse(json.valueToTree(result).toString().contains("patientId"));
    }

    @Test
    void historyUsesLoginOrgIdWhileDocumentsUseHisCode() {
        ObjectNode query = json.createObjectNode().put("start", 0).put("limit", 1);
        query.putObject("params");
        expect(HISTORY, query, page(1, stay("A").put("idOrg", "ORG")));
        history("A", stay("A").put("idOrg", "ORG"));
        ObjectNode param = json.createObjectNode().put("idApp", "41").put("idHospital", "A").put("idTet", "T");
        expect(DIRECTORY, param, json.createObjectNode().put("code", 200)
            .set("data", json.createArrayNode().add(row("A", "A1"))));
        preview("A1", json.createObjectNode().put("idMedrecdoc", "A1").put("htmlContent", "<p>正文</p>"));

        assertEquals("A", source.page(scope, new QcSource.Search(null, null, null, null, 1, 1))
            .getRecords().get(0).getAdmissionId());
        assertEquals("正文", source.body(scope, "A", "A1"));
    }

    @Test
    void documentEchoFallsBackToLoginIdOnlyIfTheRoleHasNoOrgCode() {
        role.setOrgCode(null);
        registry.register("SID", "T", cookies, System.currentTimeMillis() + 60000, role);
        directory("A", row("A", "A1").put("idOrg", "ORG"));
        preview("A1", row("A", "A1").put("idOrg", "ORG").put("htmlContent", "<p>正文</p>"));
        assertEquals("正文", source.body(scope, "A", "A1"));
    }

    @Test
    void neverAcceptsTheOtherIdentifierAsAnAlternativeForThisEndpoint() {
        ObjectNode query = json.createObjectNode().put("start", 0).put("limit", 1);
        query.putObject("params");
        expect(HISTORY, query, page(1, stay("A").put("idOrg", "HIS")));
        history("A", stay("A").put("idOrg", "HIS"));
        directory("A", row("A", "A1").put("idOrg", "ORG"));
        directory("A", row("A", "A1"));
        preview("A1", row("A", "A1").put("idOrg", "ORG").put("htmlContent", "<p>正文</p>"));

        assertThrows(ServiceUnavailableException.class, () -> source.page(scope,
            new QcSource.Search(null, null, null, null, 1, 1)));
        assertThrows(ServiceUnavailableException.class, () -> source.directory(scope, "A"));
        assertThrows(ServiceUnavailableException.class, () -> source.directory(scope, "A"));
        assertThrows(ServiceUnavailableException.class, () -> source.body(scope, "A", "A1"));
    }

    @Test
    void datedTitlesUseOnlyTheExactDocumentTypeAndKeepTheOriginalRevision() {
        directory("A", row("A", "A1").put("naMed", "11.19 14:44  入院记录"),
            row("A", "A2").put("naMed", "11.19 14:50  首次病程记录"),
            row("A", "A3").put("naMed", "11.19 15:41 日常病程记录").put("fgCheck", "0"),
            row("A", "A4").put("naMed", "02.29 09:01　出院记录"),
            row("A", "A5").put("naMed", "11.19 15:41 首次病程录"),
            row("A", "A6").put("naMed", "11.19 15:41 出院小结").put("fgCheck", "2"));
        directory("A", row("A", "A1").put("naMed", "11.19 14:45 入院记录"));
        Admission record = source.directory(scope, "A");
        assertFalse(record.isSeparate());
        assertEquals("入院记录", record.document("A1").getType());
        assertEquals("首次病程记录", record.document("A2").getType());
        assertEquals("日常病程记录", record.document("A3").getType());
        assertEquals("草稿", record.document("A3").getState());
        assertTrue(record.document("A3").eligible());
        assertEquals("出院记录", record.document("A4").getType());
        assertEquals("首次病程记录", record.document("A5").getType());
        assertEquals("出院记录", record.document("A6").getType());
        assertEquals("11.19 15:41 出院小结", record.metadata().document("A6").getOriginalTitle());
        assertTrue(record.document("A6").eligible());
        assertNull(record.document("A1").getTime());
        assertEquals("2026-12-01 15:00:00", record.document("A1").getTitleTime());
        assertNotEquals(record.document("A1").getVersion(), source.directory(scope, "A").document("A1").getVersion());
    }

    @ParameterizedTest
    @ValueSource(strings = {"11.19 14:44 家庭病床入院登记表", "11.19 14:44 入院记录补充", "02.30 12:59 入院记录",
        "11.19 24:00 出院小结", "出院小结补充", "出院小结（护理）", "11.19 24:00 入院记录", "11.19 14:44入院记录", "前缀 11.19 14:44 入院记录", "11.19 14:44 11.19 14:44 入院记录"})
    void unrelatedOrMalformedTitlesStayUnchangedAndUnscored(String title) {
        directory("A", row("A", "one").put("naMed", title));
        Document doc = source.directory(scope, "A").document("one");
        assertEquals("佐证", doc.getState());
        assertEquals(title, doc.getType());
    }

    @ParameterizedTest
    @ValueSource(strings = {"再次入院记录", "再入院记录", "死亡记录", "24小时内入出院记录", "24小时内入院死亡记录"})
    void timestampsDoNotHideSpecialAdmissions(String type) {
        directory("A", row("A", "one").put("naMed", "03.02 09:06  " + type));
        assertTrue(source.directory(scope, "A").isSeparate());
    }

    @Test
    void emptyHistoryStopsAndIncompleteOrRepeatedPagesFailClosed() {
        ObjectNode query = json.createObjectNode().put("start", 0).put("limit", 2);
        query.putObject("params");
        expect(HISTORY, query, page(0));
        expect(HISTORY, query, page(2, stay("A")));
        expect(HISTORY, query, page(2, stay("A"), stay("A")));
        expect(HISTORY, query, page(1, stay("A")).put("total", -1));
        QcSource.Search search = new QcSource.Search(null, null, null, null, 1, 2);
        assertTrue(source.page(scope, search).getRecords().isEmpty());
        for (int i = 0; i < 3; i++) {
            assertThrows(ServiceUnavailableException.class, () -> source.page(scope, search));
        }
    }

    @Test
    void separateScoringUsesPreciseTimesAndExplicitSpecialStaySignals() {
        ObjectNode data = stay("A").put("dtOutHos", "2026-12-02 11:59:59");
        assertTrue(source.admission(data).isSeparate());
        assertFalse(source.admission(data.put("dtOutHos", "2026-12-02 12:00:00")).isSeparate());
        assertFalse(source.admission(data.put("dtOutHos", "2026-12-02")).isSeparate());
        assertFalse(source.admission(data.put("dtOutHos", "2026-11-30 00:00:00")).isSeparate());
        assertTrue(source.admission(stay("A").put("repeatIptFag", "是")).isSeparate());
        assertTrue(source.admission(stay("A").put("dtInHos", 1760000000000L)
            .put("dtOutHos", 1760001800000L)).isSeparate());
        directory("A", row("A", "one").put("naMed", "死亡记录"), row("A", "two").put("naMed", "首次病程录"));
        Admission special = source.directory(scope, "A");
        assertTrue(special.isSeparate());
        assertEquals("首次病程记录", special.document("two").getType());
    }

    @Test
    void admissionIncludesEmptyStaysAndUnclassifiedCourseNotesWithoutPrefetchingContent() {
        directory("A", row("A","A1"), row("A","A2").put("naMed","上级查房记录").put("medType","1"),
            row("A","A3").put("fgCheck", "0"));
        directory("C");
        Admission record = source.directory(scope, "A");
        assertEquals(3, record.getDocuments().size());
        assertEquals("A1", record.getDocuments().get(0).getId());
        assertNull(record.document("A1").getTime());
        assertEquals("2026-12-01 15:00:00", record.document("A1").getTitleTime());
        assertEquals("佐证", record.document("A2").getState());
        assertEquals("上级查房记录", record.document("A2").getType());
        assertEquals("草稿", record.document("A3").getState());
        assertNull(record.document("A3").getBody());
        assertNull(json.valueToTree(record).get("documents").get(0).get("sourceId"));
        assertTrue(source.get(scope,"C").getDocuments().isEmpty());
    }

    @Test
    void previewUsesOnlySingleDocumentHtmlIncludingTablesAndEntities() {
        directory("B", row("B","B1"), row("B","B2"));
        ObjectNode sample = json.createObjectNode().put("idMedrecdoc","B1").put("naMed","入院记录")
            .put("idApp","41").put("printMark","2").put("htmlContent",
                "<div>主诉<br>模拟&#39;病程&#39;&amp;记录</div><style>忽略</style><script>忽略</script>"
                + "<table><tr><td>合成</td><td>&lt;5</td></tr><tr><td>第二行</td></tr></table>");
        sample.putArray("children").addObject().put("name", "仅为定义");
        preview("B1", sample);
        assertEquals("主诉\n模拟'病程'&记录\n合成\t<5\n第二行", source.body(scope,"B","B1"));
    }

    @Test
    void foreignDocumentAndUnknownAdmissionNeverReachPreview() {
        history("X");
        directory("B", row("B", "B1"));
        assertThrows(BusinessException.class, () -> source.body(scope, "X", "B1"));
        assertThrows(BusinessException.class, () -> source.body(scope, "B", "A1"));
    }

    @Test
    void invalidHistoryCannotTriggerDirectoryQuery() {
        history("A", stay("B"));
        history("A", stay("A").put("idTet","other"));
        history("A", stay("A"), stay("A"));
        history("A", stay("A").put("idOrg","other"));
        for (int i = 0; i < 4; i++) {
            assertThrows(ServiceUnavailableException.class, () -> source.directory(scope,"A"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"idOrg", "idTet", "idApp", "idHospital", "idPatient", "repeat", "missingDoc", "missingStay"})
    void rejectsIncompleteAndMisattributedDirectory(String condition) {
        ObjectNode last = row("A","A3");
        if ("repeat".equals(condition)) last.put("idMedrecdoc","A2");
        else if ("missingDoc".equals(condition)) last.remove("idMedrecdoc");
        else if ("missingStay".equals(condition)) last.remove("idHospital");
        else last.put(condition,"other");
        directory("A", row("A","A1"), row("A","A2"), last);
        assertThrows(ServiceUnavailableException.class, () -> source.body(scope,"A","A1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"idOrg", "idTet", "idApp", "idHospital", "idPatient", "idMedrecdoc", "missingDoc"})
    void rejectsContradictoryPreviewEvenDuringFullRead(String field) {
        directory("B", row("B", "B1"));
        ObjectNode doc = row("B","B1").put("htmlContent", "<div>不能合并</div>");
        if ("missingDoc".equals(field)) doc.remove("idMedrecdoc");
        else doc.put(field,"changed");
        preview("B1", doc);
        assertThrows(ServiceUnavailableException.class, () -> source.get(scope,"B"));
    }

    @Test
    void failedReadPreservesKnownDocumentAndOtherContent() {
        directory("B", row("B","B1"), row("B","B2"), row("B","B3"));
        http.expect(requestTo(PREVIEW)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        preview("B2", row("B","B2").put("htmlContent","<div>&nbsp;</div>").put("xmlContent","do not read"));
        preview("B3", row("B","B3").put("printMark","1").put("htmlContent","<p>正文</p>"));
        Admission loaded = source.get(scope,"B");
        Document failed = loaded.document("B1");
        assertTrue(failed.available());
        assertFalse(failed.readable());
        assertEquals("已写", failed.getState());
        assertFalse(loaded.document("B2").readable());
        assertEquals("正文", loaded.document("B3").getBody());
    }

    @Test
    void businessErrorsAreNotEmptyArrays() {
        history("A", stay("A"));
        http.expect(requestTo(DIRECTORY)).andRespond(withSuccess(
            "{\"code\":200,\"body\":{\"code\":\"PARAM_ERR\",\"message\":\"private\",\"data\":[]}}", MediaType.APPLICATION_JSON));
        ServiceUnavailableException error = assertThrows(ServiceUnavailableException.class, () -> source.directory(scope,"A"));
        assertFalse(error.getMessage().contains("private"));
    }

    @Test
    void sessionBoundToExactIdentityAndNeverReplacedByAnotherLogin() {
        for (Scope wrong : Arrays.asList(new Scope("X","ORG","USER","SID","ROLE",true),
            new Scope("T","X","USER","SID","ROLE",true), new Scope("T","ORG","X","SID","ROLE",true),
            new Scope("T","ORG","USER","SID","X",true))) {
            assertThrows(ForbiddenException.class, () -> source.directory(wrong, "A"));
        }
        registry.register("OTHER", "T", cookies, System.currentTimeMillis() + 60000, role);
        registry.removeSession("SID");
        assertThrows(ConflictException.class, () -> source.directory(scope, "A"));
        registry.register("SID", "T", new BbpCookieJar(), System.currentTimeMillis() + 60000, role);
        assertThrows(ConflictException.class, () -> source.directory(scope, "A"));
    }

    @Test
    void expiredSessionDuringRateLimitWaitCannotReadUnderAnotherSession() {
        PhisEmrClient client = mock(PhisEmrClient.class);
        source = new PhisQcSource(client, new PhisSessionScope(mode, registry));
        when(client.queryHosVisitHistory(cookies, 0, 1, null, null, null, null, "A")).thenAnswer(call -> {
            registry.removeSession("SID");
            registry.register("OTHER", "T", cookies, System.currentTimeMillis() + 60000, role);
            throw new OutboundSecurityService.RateLimitException(1);
        });
        assertThrows(ConflictException.class, () -> source.directory(scope, "A"));
        org.mockito.Mockito.verify(client).queryHosVisitHistory(cookies, 0, 1, null, null, null, null, "A");
        verifyNoMoreInteractions(client);
    }

    @Test
    void interruptedRateLimitWaitStopsBeforeRetryAndPreservesTheInterrupt() {
        PhisEmrClient client = mock(PhisEmrClient.class);
        source = new PhisQcSource(client, new PhisSessionScope(mode, registry));
        when(client.queryHosVisitHistory(cookies, 0, 1, null, null, null, null, "A")).thenAnswer(call -> {
            Thread.currentThread().interrupt();
            throw new OutboundSecurityService.RateLimitException(100);
        });
        try {
            assertThrows(BusinessException.class, () -> source.directory(scope, "A"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        org.mockito.Mockito.verify(client).queryHosVisitHistory(cookies, 0, 1, null, null, null, null, "A");
        verifyNoMoreInteractions(client);
    }

    @Test
    void authenticationAndUpstreamFailuresAreNotEmptyPages() {
        http.expect(requestTo(HISTORY)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        ObjectNode invalid = json.createObjectNode().put("code", 200);
        invalid.putObject("body").put("code", 403);
        http.expect(requestTo(HISTORY)).andRespond(withSuccess(invalid.toString(),MediaType.APPLICATION_JSON));
        http.expect(requestTo(HISTORY)).andRespond(withSuccess("malformed",MediaType.APPLICATION_JSON));
        assertThrows(ConflictException.class, () -> source.directory(scope,"A"));
        assertThrows(ConflictException.class, () -> source.directory(scope,"A"));
        assertThrows(ServiceUnavailableException.class, () -> source.directory(scope,"A"));
    }
}
