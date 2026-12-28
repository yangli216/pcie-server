package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityProperties;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpSessionRegistry;
import com.regionalai.floatingball.server.modules.auth.config.AdminAuthMode;
import com.regionalai.floatingball.server.modules.auth.config.AdminSecurityProperties;
import com.regionalai.floatingball.server.modules.config.dto.ResolvedAiConfig;
import com.regionalai.floatingball.server.modules.config.service.ConfigService;
import com.regionalai.floatingball.server.modules.emrqc.config.EmrQcProperties;
import com.regionalai.floatingball.server.modules.emrqc.service.SensitiveDataMasker;
import com.regionalai.floatingball.server.modules.org.entity.AiOrg;
import com.regionalai.floatingball.server.modules.org.mapper.AiOrgMapper;
import com.regionalai.floatingball.server.modules.phisemr.service.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.context.support.TestPropertySourceUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.mockito.Mockito.*;

/** Real Spring selection, PHIS and OpenAI clients. Synthetic servers and data on loopback only. */
final class InpatientQcLoopback implements AutoCloseable {
    private final HttpServer server;
    private final ObjectMapper json;
    final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    final List<String> reads = new CopyOnWriteArrayList<>();
    final List<JsonNode> prompts = new CopyOnWriteArrayList<>();
    final ResolvedAiConfig model = new ResolvedAiConfig();
    volatile Consumer<ObjectNode> changeAnswer = answer -> {};
    volatile String changedBody = "";
    volatile boolean unavailable, empty, foreign;
    volatile String protocolFailure;
    volatile boolean compareDischargeTitles, draftsOnly, draftDischarge;
    final AtomicInteger attempts = new AtomicInteger();

    // Simulate just the last millisecond of the first host window, keeping the actual HTTP transport.
    void shortWindow() {
        OutboundSecurityService nextWindow = new OutboundSecurityService(context.getBean(OutboundSecurityProperties.class));
        OutboundSecurityService guard = spy(context.getBean(OutboundSecurityService.class));
        doAnswer(call -> {
            if (attempts.incrementAndGet() > 121) return nextWindow.acquireHttp(call.getArgument(0), call.getArgument(1));
            try {
                return call.callRealMethod();
            } catch (OutboundSecurityService.RateLimitException exhausted) {
                if (attempts.get() != 121 || exhausted.getRetryAfterMillis() <= 0) throw exhausted;
                throw new OutboundSecurityService.RateLimitException(1);
            }
        }).when(guard).acquireHttp(anyString(), anyString());
        org.springframework.test.util.ReflectionTestUtils.setField(context.getBean(PhisHttpTransport.class),
            "outboundSecurityService", guard);
    }

    volatile int cohort;

    InpatientQcLoopback(InpatientQcFixture fixture) throws IOException {
        json = fixture.json;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", this::handle);
        server.start();
        try {
            AdminSecurityProperties admin = new AdminSecurityProperties();
            admin.getAuth().setMode("bbp");
            admin.getAuth().getBbp().setBaseUrl(base + "/phis");
            model.setApiKey("synthetic-key");
            model.setBaseUrl(base + "/v1/");
            model.setModel("synthetic-model");
            AiOrg org = new AiOrg();
            org.setIdRegion("WIRE-REGION");
            AiOrgMapper orgs = mock(AiOrgMapper.class);
            when(orgs.selectById("SIM-ORG")).thenReturn(org);
            ConfigService configs = mock(ConfigService.class);
            when(configs.resolveByScope("SIM-ORG", "WIRE-REGION")).thenReturn(model);
            TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                "floating-ball.inpatient-qc.enabled=true", "floating-ball.inpatient-qc.simulation-enabled=false",
                "floating-ball.inpatient-qc.analysis-timeout-seconds=5");
            context.registerBean(ObjectMapper.class, () -> json);
            context.registerBean(AdminSecurityProperties.class, () -> admin);
            context.registerBean(BbpSessionRegistry.class, () -> fixture.sessions);
            context.registerBean(QcStandard.class, () -> fixture.standard);
            context.registerBean(QcStore.class, () -> fixture.database.store(context.getBean(QcAccess.class), json));
            context.registerBean(ConfigService.class, () -> configs);
            context.registerBean(AiOrgMapper.class, () -> orgs);
            context.register(QcRuntime.class, QcWorkbench.class, QcExecutionLogs.class, QcTasks.class, InpatientQcController.class,
                OutboundSecurityProperties.class, OutboundSecurityService.class, EmrQcProperties.class, AdminAuthMode.class,
                PhisSessionScope.class, PhisContentNormalizer.class, PhisHttpTransport.class, PhisEmrClient.class,
                SensitiveDataMasker.class);
            context.refresh();
        } catch (RuntimeException ex) {
            close();
            throw ex;
        }
    }

    InpatientQcController controller() { return context.getBean(InpatientQcController.class); }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            byte[] bytes = org.springframework.util.StreamUtils.copyToByteArray(exchange.getRequestBody());
            JsonNode request = json.readTree(bytes);
            String path = exchange.getRequestURI().getPath();
            check("POST".equals(exchange.getRequestMethod()));
            boolean ai = "/v1/chat/completions".equals(path);
            String cookie = exchange.getRequestHeaders().getFirst("Cookie");
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            JsonNode response;
            if (ai) {
                check(cookie == null && "Bearer synthetic-key".equals(auth));
                response = answer(request);
            } else {
                check(path.startsWith("/phis/api/phis.aiAdapterService/") && auth == null && "tk=synthetic".equals(cookie));
                check(request.isArray() && request.size() == 1 && request.get(0).isObject());
                response = read(path.substring(path.lastIndexOf('/') + 1), request.get(0));
            }
            byte[] data = json.writeValueAsBytes(response);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(ai && unavailable ? 503 : 200, data.length);
            exchange.getResponseBody().write(data);
        } catch (Exception ex) {
            protocolFailure = exchange.getRequestURI().getPath();
            exchange.sendResponseHeaders(500, -1);
        } finally {
            exchange.close();
        }
    }

    private JsonNode read(String method, JsonNode param) {
        reads.add(method);
        ObjectNode result = json.createObjectNode().put("code", 200);
        if ("queryHosVisitHistory".equals(method)) {
            check(param.has("start") && param.has("limit") && param.has("params"));
            JsonNode params = param.path("params");
            check(!params.has("idTet") && !params.has("idOrg") && !params.has("idPi"));
            List<String> ids = new ArrayList<>();
            for (int row = 1; row <= (cohort > 0 ? cohort : 2); row++) {
                String id = "STAY-" + (10000 + row);
                if (!empty && (!params.has("idAdsn") || id.equals(params.path("idAdsn").asText()))) ids.add(id);
            }
            ObjectNode page = result.putObject("body").put("total", ids.size());
            ArrayNode items = page.putArray("items");
            int start = param.path("start").asInt();
            for (int i = start; i < Math.min(start + param.path("limit").asInt(), ids.size()); i++) {
                String id = ids.get(i);
                items.addObject().put("idAdsn", id).put("idOrg", "SIM-ORG").put("idPi", "WIRE-PATIENT").put("naPi", "合成患者甲")
                    .put("inHosAge", "43岁").put("hosDiag", "合成诊断").put("cdHos", "ZY999001").put("idDep", "D08").put("sdAdsnStatus", "9")
                    .put("dtInHos", LocalDate.now().minusDays(3 + i) + " 08:00:00")
                    .put("dtOutHos", LocalDate.now() + " 10:00:00");
            }
            return result;
        }
        check("41".equals(param.path("idApp").asText()) && "SIM-TENANT".equals(param.path("idTet").asText()));
        if ("getLookMedList".equals(method)) {
            String stay = param.path("idHospital").asText();
            check(stay.matches(cohort > 0 ? "STAY-10[0-9]{3}" : "STAY-1000[12]") && param.size() == 3);
            ArrayNode docs = result.putObject("body").put("code", 200).putArray("data");
            String[] types = {"01.01 09:00  入院记录", "01.01 09:05  首次病程记录", "01.01 09:10 日常病程记录",
                "01.02 10:00 出院记录", "检验报告"};
            if (compareDischargeTitles && "STAY-10002".equals(stay)) types[3] = "出院小结";
            if (cohort > 0 && "STAY-10001".equals(stay)) return result;
            String flag = draftsOnly ? "0" : compareDischargeTitles ? "2" : "1";
            for (int index = 0; index < types.length; index++) {
                if (cohort > 0 && "STAY-10002".equals(stay) && index != 4) continue;
                docs.addObject().put("idApp", "41").put("idTet", "SIM-TENANT").put("idOrg", "SIM-HIS")
                    .put("idPatient", "WIRE-PATIENT").put("idHospital", stay).put("naMed", types[index])
                    .put("idMedrecdoc", stay + "-" + index).put("fgCheck", draftDischarge && index == 3 ? "0" : flag).put("titleTime", "2026-01-01 09:00:00");
            }
            return result;
        }
        check("getMedContentLook".equals(method) && "0".equals(param.path("courseShow").asText()) && param.size() == 4);
        String doc = param.path("idMedrecdoc").asText();
        check(doc.matches("STAY-1000[12]-[0-4]"));
        String[] text = {"主诉：咳嗽三天。现病史：昨日在社区门诊口服止咳药。", "首次病程：门诊就诊后入院。",
            "日常病程：咳嗽较前减轻。", "出院记录：症状缓解。", "检验报告：合成结果。"};
        result.putObject("data").put("idApp", foreign ? "42" : "41").put("idMedrecdoc", doc)
            .put("idHospital", doc.substring(0, doc.lastIndexOf('-')))
            .put("htmlContent", "<p>姓名：合成患者甲 住院号：ZY999001 电话：13812345678</p><p>"
                + text[Integer.parseInt(doc.substring(doc.length() - 1))] + changedBody + "</p>");
        return result;
    }

    private JsonNode answer(JsonNode request) throws IOException {
        check(model.getModel().equals(request.path("model").asText()) && !request.path("stream").asBoolean());
        check(!request.path("enable_thinking").asBoolean(true));
        if ("Qwen3-32B".equals(model.getModel())) {
            check(!request.at("/chat_template_kwargs/enable_thinking").asBoolean(true));
            check("json_schema".equals(request.at("/response_format/type").asText()));
        } else {
            check(!request.has("chat_template_kwargs"));
            check(!request.has("response_format"));
        }
        String system = request.at("/messages/0/content").asText();
        check(system.contains("其他章节已有等效内容") && system.contains("脱敏占位符"));
        check(system.contains("可执行的书写建议") && system.contains("不编造补写内容"));
        check(system.contains("草稿按当前正文") && system.contains("书写复核优先级"));
        String content = request.at("/messages/1/content").asText();
        for (String secret : new String[]{"合成患者甲", "ZY999001", "13812345678", "STAY-1000", "WIRE-PATIENT", "SIM-TENANT"}) {
            check(!content.contains(secret));
        }
        JsonNode input = json.readTree(content);
        prompts.add(input);
        if (input.path("rules").has("13.2")) {
            check(input.at("/rules/13.1/ORDER_CHANGE").asText().contains("只在 13.2 核对"));
            check(input.at("/rules/13.2/CHANGE_RESPONSE").asText().contains("合并报一次"));
        }
        String target = input.path("target").asText();
        check(input.path("documents").path(target).has("text"));
        input.path("documents").fields().forEachRemaining(e ->
            check(e.getKey().equals(target) == e.getValue().path("isTarget").asBoolean()));
        if (request.has("response_format")) {
            JsonNode schema = request.at("/response_format/json_schema/schema/properties");
            check(target.equals(schema.at("/target/enum/0").asText()));
            JsonNode variants = schema.at("/checks/items/anyOf");
            check(variants.size() == 5);
            for (JsonNode variant : variants) {
                JsonNode fields = variant.path("properties");
                boolean problem = "发现问题".equals(fields.at("/verdict/enum/0").asText());
                check(fields.at("/clause/enum").equals(input.path("requiredClauses")));
                check(fields.has("event") == problem && fields.has("defect") == problem);
                check(fields.has("severity") == problem && fields.has("advice") == problem);
                if (problem) {
                    check(fields.at("/severity/enum").size() == 4);
                    check(variant.path("required").size() == fields.size());
                }
                check(!fields.has("evidence") || !fields.has("evidenceId"));
                check(!variant.path("additionalProperties").asBoolean(true));
            }
        }
        JsonNode options = input.path("quoteOptions");
        for (int i = 1; i <= options.size(); i++) {
            String quote = options.path("Q" + i).asText();
            check(!quote.isEmpty() && input.path("documents").path(target).path("text").asText().contains(quote));
        }
        ObjectNode answer = json.createObjectNode().put("target", target);
        ArrayNode checks = answer.putArray("checks");
        input.path("rules").fieldNames().forEachRemaining(key -> {
            ObjectNode row = checks.addObject().put("clause", key).put("verdict", "待核实").put("explanation", "待核实相关资料");
            if ("04.3".equals(key)) {
                row.put("verdict", "发现问题").put("defect", "TREATMENT_EFFECT").put("event", target + "-1")
                    .put("evidence", "昨日在社区门诊口服止咳药").put("explanation", "现病史缺入院前治疗效果")
                    .put("advice", "核实治疗效果记录").put("severity", "medium");
            }
        });
        changeAnswer.accept(answer);
        ObjectNode response = json.createObjectNode();
        response.putArray("choices").addObject().put("finish_reason", "stop").putObject("message")
            .put("content", answer.toString());
        return response;
    }

    private static void check(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Unexpected synthetic request");
    }

    @Override
    public void close() {
        context.close();
        server.stop(0);
    }
}
