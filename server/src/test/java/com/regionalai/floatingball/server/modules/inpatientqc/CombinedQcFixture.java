package com.regionalai.floatingball.server.modules.inpatientqc;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.common.util.AesUtils;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpCookieJar;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpDirectoryService;
import com.regionalai.floatingball.server.modules.auth.config.AdminAuthMode;
import com.regionalai.floatingball.server.modules.auth.config.AdminSecurityProperties;
import com.regionalai.floatingball.server.modules.auth.dto.AdminCurrentUser;
import com.regionalai.floatingball.server.modules.auth.dto.BbpRoleView;
import com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig;
import com.regionalai.floatingball.server.modules.config.service.ConfigService;
import com.regionalai.floatingball.server.modules.emrqc.config.EmrQcProperties;
import com.regionalai.floatingball.server.modules.emrqc.controller.AdminEmrQcController;
import com.regionalai.floatingball.server.modules.emrqc.controller.AdminEmrQcLogController;
import com.regionalai.floatingball.server.modules.emrqc.entity.AiEmrQcRecord;
import com.regionalai.floatingball.server.modules.emrqc.entity.AiEmrQcTask;
import com.regionalai.floatingball.server.modules.emrqc.mapper.*;
import com.regionalai.floatingball.server.modules.emrqc.service.*;
import com.regionalai.floatingball.server.modules.org.mapper.AiOrgMapper;
import com.regionalai.floatingball.server.modules.phisemr.service.*;
import com.regionalai.floatingball.server.modules.region.mapper.AiRegionMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Collections;
import java.util.stream.Collectors;

import static org.mockito.Mockito.*;

/** One synthetic account, one outpatient document and the inpatient simulation. Test classpath only. */
final class CombinedQcFixture implements AutoCloseable {
    final InpatientQcFixture inpatient = new InpatientQcFixture();
    final EmrQcProperties properties = new EmrQcProperties();
    final EmrQcAiClient ai = mock(EmrQcAiClient.class);
    final MockMvc mvc;
    final Object[] outpatientControllers;
    private final EmrQcTaskService tasks;
    private volatile AiEmrQcRecord record;
    private volatile AiEmrQcTask task;

    final InpatientQcLoopback loopback;

    CombinedQcFixture() throws IOException {
        this(false);
    }

    CombinedQcFixture(boolean wire) throws IOException {
        properties.setEnabled(true);
        AdminCurrentUser user = inpatient.user;
        user.setIdOrg(user.getBbpOrgId());
        user.setBbpRoleId("SIM-ROLE");
        BbpRoleView role = new BbpRoleView();
        role.setTenantId(user.getBbpTenantId());
        role.setUserId(user.getBbpUserId());
        role.setRoleId(user.getBbpRoleId());
        role.setOrgId(user.getBbpOrgId());
        role.setOrgCode("SIM-HIS");
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.SET_COOKIE, "tk=synthetic; HttpOnly");
        BbpCookieJar cookies = new BbpCookieJar();
        cookies.capture(headers);
        inpatient.sessions.register(user.getAuthSessionId(), user.getBbpTenantId(), cookies,
            System.currentTimeMillis() + 3600000L, role);
        AdminSecurityProperties admin = new AdminSecurityProperties();
        admin.getAuth().setMode("bbp");
        EmrQcAccess access = new EmrQcAccess(new PhisSessionScope(new AdminAuthMode(admin), inpatient.sessions));
        PhisRecordCache cache = new PhisRecordCache();
        ObjectMapper json = inpatient.json;
        PhisContentNormalizer normalizer = new PhisContentNormalizer(json);
        PhisEmrClient phis = new PhisEmrClient(json,
            (service, rpc, jar) -> response(rpc.get(0).asText(), rpc.at("/1/0")), normalizer);
        ConfigService config = mock(ConfigService.class);
        ResolvedAiConfig model = new ResolvedAiConfig();
        model.setModel("模拟模型");
        model.setBaseUrl("https://simulation.invalid");
        when(config.resolveByScope("SIM-ORG", null)).thenReturn(model);
        when(ai.analyze(eq(model), anyString())).thenAnswer(call -> {
            EmrQcAiClient.Result result = new EmrQcAiClient.Result();
            result.setScore(100);
            result.setDimensions(EmrQcRubric.dimensions().stream()
                .map(d -> EmrQcRubric.dimension(d.getCode(), d.getWeight(), null)).collect(Collectors.toList()));
            result.setFindings(Collections.emptyList());
            return result;
        });
        AiEmrQcRecordMapper records = recordStore();
        AiOrgMapper orgs = mock(AiOrgMapper.class);
        BbpDirectoryService directory = mock(BbpDirectoryService.class);
        SensitiveDataMasker masker = new SensitiveDataMasker();
        EmrQcSchemaService schema = mock(EmrQcSchemaService.class);
        EmrQcAuditService audit = new EmrQcAuditService(mock(AiEmrQcReviewLogMapper.class));
        EmrQcService outpatient = new EmrQcService(properties, schema, access, cache, phis, normalizer,
            masker, ai, new EmrQcWriter(records, mock(AiEmrQcFindingMapper.class)), audit, config, records,
            orgs, json, directory, new AesUtils("test-secret-key"));
        tasks = new EmrQcTaskService(properties, schema, outpatient, audit, taskStore(), json, masker);
        EmrQcLogService logs = new EmrQcLogService(records, orgs, mock(AiRegionMapper.class),
            directory, access, cache, schema, properties, outpatient);
        outpatientControllers = new Object[]{new AdminEmrQcController(outpatient, tasks), new AdminEmrQcLogController(logs)};
        loopback = wire ? new InpatientQcLoopback(inpatient) : null;
        mvc = wire ? inpatient.mvcWith(loopback.controller(), outpatientControllers) : inpatient.mvc(outpatientControllers);
    }

    private JsonNode response(String method, JsonNode params) {
        ObjectMapper json = inpatient.json;
        if ("getInitDataUser".equals(method)) return json.createArrayNode();
        if (!"42".equals(params.path("idApp").asText())) throw new IllegalArgumentException(method);
        String time = LocalDate.now() + " 09:30:00";
        ObjectNode row = json.createObjectNode().put("idMedrecdoc", "OP-SIM").put("idOrg", "SIM-HIS")
            .put("idApp", "42").put("fgCheck", "2").put("name", "模拟门诊患者").put("naMed", "模拟门诊病历")
            .put("titleTime", time).put("createTime", time).put("updateTime", time)
            .put("insertDept", "模拟科室").put("insertUser", "模拟医生");
        if ("queryHistoryRecord".equals(method) && "SIM-HIS".equals(params.at("/orgIdList/0").asText())) {
            return json.createObjectNode().put("total", 1).set("list", json.createArrayNode().add(row));
        }
        if ("getMedContentPreview".equals(method) && "OP-SIM".equals(params.path("idMedrecdoc").asText())) {
            return row.put("htmlContent", "<p>主诉：咳嗽三天</p><p>过敏史：否认过敏史</p>")
                .put("xmlContent", "[{\"ARTICLE\":\"主诉\",\"eles\":[{\"NAME\":\"主诉\",\"TEXT\":\"咳嗽三天\"}]},"
                    + "{\"ARTICLE\":\"既往史\",\"eles\":[{\"NAME\":\"过敏史\",\"TEXT\":\"否认过敏史\"}]}]");
        }
        throw new IllegalArgumentException(method);
    }

    @SuppressWarnings("unchecked")
    private AiEmrQcRecordMapper recordStore() {
        AiEmrQcRecordMapper records = mock(AiEmrQcRecordMapper.class);
        when(records.insert(any())).thenAnswer(call -> {
            AiEmrQcRecord saved = call.getArgument(0);
            saved.setIdQcRecord("QC-SIM");
            record = saved;
            return 1;
        });
        when(records.selectList(any())).thenAnswer(call -> record == null
            ? Collections.emptyList() : Collections.singletonList(record));
        when(records.selectById("QC-SIM")).thenAnswer(call -> record);
        when(records.selectPage(any(Page.class), any())).thenAnswer(call -> {
            Page<AiEmrQcRecord> page = call.getArgument(0);
            if (record != null) page.setRecords(Collections.singletonList(record)).setTotal(1);
            return page;
        });
        return records;
    }

    private AiEmrQcTaskMapper taskStore() {
        AiEmrQcTaskMapper tasks = mock(AiEmrQcTaskMapper.class);
        when(tasks.insert(any())).thenAnswer(call -> {
            AiEmrQcTask saved = call.getArgument(0);
            saved.setIdTask("TASK-SIM");
            task = saved;
            return 1;
        });
        when(tasks.selectById("TASK-SIM")).thenAnswer(call -> task);
        when(tasks.selectOne(any())).thenAnswer(call -> task);
        when(tasks.selectList(any())).thenAnswer(call -> task == null
            ? Collections.emptyList() : Collections.singletonList(task));
        return tasks;
    }

    @Override
    public void close() {
        if (loopback != null) loopback.close();
        tasks.shutdown();
        inpatient.close();
    }
}
