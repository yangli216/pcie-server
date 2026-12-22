package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpCookieJar;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisContentNormalizer;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisEmrClient;
import org.springframework.web.util.HtmlUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/** Synthetic, stable for the lifetime of one simulation. No clinical database access. */
class SimulatedQcSource extends PhisQcSource {
    static final String ADMISSION = "入院记录";
    static final String FIRST = "首次病程记录";
    static final String DAILY = "日常病程记录";
    static final String DISCHARGE = "出院记录";
    private static final String TENANT = "SIM-TENANT";
    private static final String ORG = "SIM-HIS";
    private final Fixtures fixtures;

    SimulatedQcSource() {
        this(new Fixtures(), new ObjectMapper());
    }

    private SimulatedQcSource(Fixtures fixtures, ObjectMapper mapper) {
        super(new PhisEmrClient(mapper, fixtures, new PhisContentNormalizer(mapper)),
            scope -> new Connection(null, ORG, TENANT));
        this.fixtures = fixtures;
    }

    @Override
    Admission admission(JsonNode item) {
        Admission stay = super.admission(item);
        Admission sample = fixtures.stay(stay.getAdmissionId());
        return new Admission(stay.getAdmissionId(), stay.getInpatientNo(), stay.getName(), sample.getDepartment(),
            sample.getDoctor(), stay.getAdmitted(), stay.getDischarged(), stay.getStage(), sample.isSeparate(),
            stay.getPatientId(), Collections.emptyMap(), Collections.emptyList());
    }

    @Override
    public Admission withDirectory(QcAccess.Scope scope, Admission stay) {
        Admission directory = super.withDirectory(scope, stay);
        Admission sample = fixtures.stay(stay.getAdmissionId());
        List<Document> docs = new ArrayList<>();
        for (Document row : directory.getDocuments()) {
            String alias = row.getId().substring(stay.getAdmissionId().length() + 1);
            Document example = sample.document(alias);
            docs.add(new Document(alias, row.getType(), example.getTime(), row.getTitleTime(), example.getState(), null,
                row.getSourceId(), row.getVersion()));
        }
        // The synthetic missing-document scenario and outpatient evidence never come from idApp 41.
        for (Document extra : sample.getDocuments()) {
            if (!extra.available() || "佐证".equals(extra.getState())) docs.add(extra.metadata());
        }
        return directory.withDocuments(docs);
    }

    @Override
    String preview(QcAccess.Scope scope, Admission record, Document doc) {
        if ("R".equals(doc.getId())) return fixtures.stay(record.getAdmissionId()).document("R").getBody();
        return super.preview(scope, record, doc);
    }

    private static List<Admission> samples() {
        List<Admission> records = new ArrayList<>();
        LocalDate today = LocalDate.now();
        for (int i = 1; i <= 12; i++) {
            boolean inpatient = i == 5 || i == 10;
            boolean separate = i == 6;
            String id = "SIM-" + (100 + i);
            LocalDate date = today.minusDays(separate ? 1 : 4 + i % 3);
            String discharge = inpatient ? null : date.plusDays(separate ? 0 : 3) + " 15:00";
            List<Document> docs = new ArrayList<>();
            String history = "3天前在家受凉后缓慢起病，阵发性干咳，每次约1分钟，程度轻，近1天加重，伴少量白痰，无发热及胸痛。"
                + "昨日在社区门诊口服止咳药，具体药名不详。" + (i == 1 ? "" : "服药后咳嗽无明显缓解。")
                + "病后饮食、精神、睡眠及大小便如常。";
            String admission = "主诉\n咳嗽3天，加重1天。\n\n现病史\n" + history
                + "\n\n既往史\n否认食物及药物过敏史。\n\n初步诊断\n急性支气管炎。"
                + (i == 2 ? "\n补充诊断  低钾血症。" : "");
            docs.add(new Document("A", ADMISSION, i == 4 ? null : i == 7 ? date.plusDays(1) + " 10:00" : date + " 10:00",
                i == 4 ? "节选" : "已写", i == 4 ? admission.substring(0, 50) : admission));
            docs.add(new Document("F", FIRST, date + " 11:00", "已写",
                "病例特点\n急性起病，咳嗽伴少量白痰。\n\n拟诊讨论\n结合病史，考虑急性支气管炎。\n\n诊疗计划\n完善血常规，观察咳嗽变化。"));
            docs.add(new Document("D1", DAILY, date + " 14:30", "已写",
                i == 3 ? "14:00 接到危急值报告。\n14:15 抢救结束。" : "咳嗽较前缓解，继续观察。"));
            if (!separate) {
                docs.add(new Document("D2", DAILY, date.plusDays(1) + " 10:30", "已写",
                    i == 2 ? "今日咳嗽减轻，继续原方案。" : i == 3 ? "此时补记昨日14:15结束的抢救记录。" : "咳嗽减轻，无发热。"));
            }
            if (!inpatient) {
                docs.add(new Document("E", DISCHARGE, i == 8 ? null : discharge, i == 8 ? "未写" : "已写",
                    i == 8 ? null : "入院情况\n咳嗽3天，加重1天。\n\n诊疗经过\n入院后对症治疗，咳嗽好转。"
                        + "\n\n出院诊断\n急性支气管炎。" + (i == 2 ? "低钾血症。" : "") + "\n\n出院医嘱\n一周后门诊复诊。"));
            }
            docs.add(new Document("R", "门诊记录", date.minusDays(1) + " 14:00", "佐证",
                "当日口服止咳药后咳嗽无明显缓解。"));
            records.add(new Admission(id, "ZY" + (1000 + i), "模拟患者" + i,
                i % 2 == 1 ? "内科" : "全科医学科", i % 2 == 1 ? "模拟甲" : "模拟乙",
                date + " 08:00", discharge, inpatient ? "在院" : "已出院", separate, "PI-" + id, Collections.emptyMap(), Collections.unmodifiableList(docs)));
        }
        return records;
    }

    /** Same RPC and result shapes as the HTTP adapter, without credentials or a network fallback. */
    private static final class Fixtures implements PhisEmrClient.Transport {
        private final ObjectMapper json = new ObjectMapper();
        private final List<Admission> data = samples();

        private Admission stay(String id) {
            return data.stream().filter(a -> a.getAdmissionId().equals(id)).findFirst().orElseThrow(this::invalid);
        }

        @Override
        public JsonNode exchange(String service, ArrayNode rpc, BbpCookieJar cookies) {
            if (cookies != null || !"phis.aiAdapterService".equals(service) || rpc.size() != 2
                || !rpc.path(1).isArray() || rpc.get(1).size() != 1) throw invalid();
            String method = rpc.get(0).asText();
            JsonNode param = rpc.at("/1/0");
            if ("queryHosVisitHistory".equals(method)) return history(param);
            if (!"41".equals(param.path("idApp").textValue()) || !TENANT.equals(param.path("idTet").textValue())) {
                throw invalid();
            }
            if ("getLookMedList".equals(method)) {
                Admission record = stay(param.path("idHospital").asText());
                ArrayNode rows = json.createArrayNode();
                record.getDocuments().stream().filter(this::inpatient)
                    .sorted(Comparator.comparing(Document::getTime, Comparator.nullsFirst(Comparator.naturalOrder())))
                    .forEach(doc -> rows.addObject().put("idApp", "41").put("idTet", TENANT).put("idOrg", ORG)
                        .put("idHospital", record.getAdmissionId()).put("idPatient", record.getPatientId())
                        .put("idMedrecdoc", key(record, doc)).put("naMed", doc.getType())
                        .put("titleTime", doc.getTime()).put("fgCheck", "1"));
                return rows;
            }
            if ("getMedContentLook".equals(method) && "0".equals(param.path("courseShow").textValue())) {
                for (Admission record : data) {
                    for (Document doc : record.getDocuments()) {
                        if (inpatient(doc) && key(record, doc).equals(param.path("idMedrecdoc").asText())) {
                            String html = "<div>" + HtmlUtils.htmlEscape(doc.getBody()).replace("\n", "<br>") + "</div>";
                            return json.createObjectNode().put("idMedrecdoc", key(record, doc)).put("idApp", "41")
                                .put("naMed", doc.getType()).put("htmlContent", html).put("printMark", "2");
                        }
                    }
                }
            }
            throw invalid();
        }

        private JsonNode history(JsonNode query) {
            JsonNode params = query.path("params");
            JsonNode dates = params.path("dtInHos");
            if (query.size() != 3 || !params.isObject() || params.has("idPi") || params.has("idOrg")
                || params.has("idTet") || (params.has("dtInHos") && dates.size() != 2)) throw invalid();
            List<Admission> found = data.stream()
                .filter(a -> !params.has("idAdsn") || a.getAdmissionId().equals(params.get("idAdsn").asText()))
                .filter(a -> !params.has("cdHos") || a.getInpatientNo().equals(params.get("cdHos").asText()))
                .filter(a -> a.getName().startsWith(params.path("naPi").asText("")))
                .filter(a -> dates.isMissingNode() || ((a.getAdmitted() + ":00").compareTo(dates.get(0).asText()) >= 0
                    && (a.getAdmitted() + ":00").compareTo(dates.get(1).asText()) <= 0))
                .sorted(Comparator.comparing(Admission::getAdmitted).reversed()).collect(Collectors.toList());
            ObjectNode result = json.createObjectNode().put("total", found.size());
            ArrayNode items = result.putArray("items");
            found.stream().skip(query.get("start").asInt()).limit(query.get("limit").asInt())
                .forEach(a -> items.addObject().put("idAdsn", a.getAdmissionId()).put("idPi", a.getPatientId())
                    .put("naPi", a.getName()).put("cdHos", a.getInpatientNo()).put("dtInHos", a.getAdmitted())
                    .put("dtOutHos", a.getDischarged()).put("sdAdsnStatus", a.getDischarged() == null ? "1" : "9"));
            return result;
        }

        private boolean inpatient(Document doc) {
            return doc.available() && !"佐证".equals(doc.getState());
        }

        private String key(Admission a, Document d) {
            return a.getAdmissionId() + "/" + d.getId();
        }

        private IllegalArgumentException invalid() {
            return new IllegalArgumentException("模拟来源仅接受合成住院查询");
        }
    }
}
