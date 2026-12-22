package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.JsonNode;
import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpCookieJar;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpSessionRegistry;
import com.regionalai.floatingball.server.modules.inpatientqc.QcAccess.Scope;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisContentNormalizer;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisEmrClient;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisSessionScope;
import org.springframework.util.StringUtils;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;

/** Live read-only PHIS gateway. Every upstream read revalidates the original session. */
class PhisQcSource implements QcSource {
    private final PhisEmrClient client;
    private final Function<Scope, Connection> connection;

    static final class Connection {
        final BbpCookieJar cookies;
        final String org;
        final String tenant;

        Connection(BbpCookieJar cookies, String org, String tenant) {
            this.cookies = cookies;
            this.org = org;
            this.tenant = tenant;
        }
    }

    PhisQcSource(PhisEmrClient client, PhisSessionScope sessions) {
        this(client, scope -> {
            BbpSessionRegistry.Session session = sessions.require(scope.getSessionId(), scope.getTenant(),
                scope.getOrg(), scope.getUser(), scope.getRole());
            return new Connection(session.getCookies(), session.getHisOrgId(), session.getTenantId());
        });
    }

    PhisQcSource(PhisEmrClient client, Function<Scope, Connection> connection) {
        this.client = client;
        this.connection = connection;
    }

    @Override
    public PageResponse<Admission> page(Scope scope, Search query) {
        long start = (query.getCurrent() - 1L) * query.getSize();
        if (start > Integer.MAX_VALUE) throw new BusinessException("请核对住院查询页码");
        Connection c = connection.apply(scope);
        JsonNode page = client.queryHosVisitHistory(c.cookies, (int) start, query.getSize(),
            query.getFrom(), query.getTo(), query.getName(), query.getInpatientNo(), null);
        int total = page.get("total").intValue();
        JsonNode items = page.get("items");
        if (items.size() != Math.min(query.getSize(), Math.max(0, total - start))) throw incomplete();
        Set<String> ids = new HashSet<>();
        List<Admission> records = new ArrayList<>();
        for (JsonNode item : items) {
            verifyScope(c, item);
            Admission record = admission(item);
            if (!ids.add(record.getAdmissionId())) throw incomplete();
            records.add(record);
        }
        return new PageResponse<>(query.getCurrent(), query.getSize(), total, records);
    }

    Admission admission(JsonNode item) {
        String status = field(item, "sdAdsnStatus");
        String discharged = field(item, "dtOutHos");
        String stage = "9".equals(status) ? "已出院" : status != null && discharged == null ? "在院" : "待核实";
        String admitted = field(item, "dtInHos");
        boolean separate = "是".equals(field(item, "repeatIptFag"))
            || ("已出院".equals(stage) && shortStay(admitted, discharged));
        Map<String, String> clinical = new LinkedHashMap<>();
        for (String key : Arrays.asList("inHosAge", "sdSex", "odsDiag", "hosDiag", "outNaDiag")) {
            if (field(item, key) != null) clinical.put(key, field(item, key));
        }
        return new Admission(required(item, "idAdsn"), field(item, "cdHos"), field(item, "naPi"),
            field(item, "idDep"), null, admitted, discharged, stage, separate,
            field(item, "idPi"), Collections.unmodifiableMap(clinical), Collections.emptyList());
    }

    private boolean shortStay(String admitted, String discharged) {
        if (admitted == null || discharged == null) return false;
        try {
            Duration duration;
            if (admitted.matches("[0-9]{13}") && discharged.matches("[0-9]{13}")) {
                duration = Duration.between(Instant.ofEpochMilli(Long.parseLong(admitted)),
                    Instant.ofEpochMilli(Long.parseLong(discharged)));
            } else {
                duration = Duration.between(LocalDateTime.parse(admitted.replace(' ', 'T')),
                    LocalDateTime.parse(discharged.replace(' ', 'T')));
            }
            return !duration.isNegative() && duration.compareTo(Duration.ofHours(24)) < 0;
        } catch (DateTimeException unknown) {
            return false;
        }
    }

    @Override
    public Admission directory(Scope scope, String id) {
        if (!StringUtils.hasText(id)) throw new BusinessException("请指定本次住院");
        Connection c = connection.apply(scope);
        JsonNode page = client.queryHosVisitHistory(c.cookies, 0, 1, null, null, null, null, id);
        int total = page.get("total").intValue();
        JsonNode items = page.get("items");
        if (total == 0 && items.isEmpty()) throw new BusinessException("未找到本机构住院记录");
        if (total != 1 || items.size() != 1 || !id.equals(required(items.get(0), "idAdsn"))) throw incomplete();
        verifyScope(c, items.get(0));
        return withDirectory(scope, admission(items.get(0)));
    }

    @Override
    public Admission withDirectory(Scope scope, Admission record) {
        Connection c = connection.apply(scope);
        String id = record.getAdmissionId();
        JsonNode rows = client.getLookMedList(c.cookies, c.tenant, id);
        String patient = record.getPatientId();
        Set<String> ids = new HashSet<>();
        List<Document> docs = new ArrayList<>();
        boolean separate = record.isSeparate();
        for (JsonNode row : rows) {
            verifyScope(c, row);
            if (!id.equals(required(row, "idHospital"))) throw incomplete();
            patient = checkPatient(patient, row);
            String key = required(row, "idMedrecdoc");
            if (!ids.add(key)) throw incomplete();
            String title = field(row, "naMed");
            if ("再次入院记录".equals(title) || "再入院记录".equals(title) || "死亡记录".equals(title)
                || "24小时内入出院记录".equals(title) || "24小时内入院死亡记录".equals(title)) separate = true;
            if ("首次病程录".equals(title)) title = "首次病程记录";
            boolean inScope = "入院记录".equals(title) || "首次病程记录".equals(title)
                || "日常病程记录".equals(title) || "出院记录".equals(title);
            String state = !inScope ? "佐证" : "0".equals(field(row, "fgCheck")) ? "草稿" : "已写";
            // titleTime is not a completion time. No upstream version is required.
            docs.add(new Document(key, title == null ? "未命名文书" : title, null,
                field(row, "titleTime"), state, null, key, fingerprint(row)));
        }
        return record.withDocuments(docs, patient, separate);
    }

    private String fingerprint(JsonNode row) {
        Map<String, JsonNode> fields = new TreeMap<>();
        row.fields().forEachRemaining(entry -> fields.put(entry.getKey(), entry.getValue()));
        return PhisContentNormalizer.sha256(fields.toString());
    }

    @Override
    public String body(Scope scope, String id, String documentId) {
        Admission record = directory(scope, id);
        Document doc = record.document(documentId);
        if (!doc.available()) throw new BusinessException("该文书未写，暂无正文");
        return preview(scope, record, doc);
    }

    @Override
    public Admission load(Scope scope, Admission record) {
        List<Document> documents = new ArrayList<>();
        for (Document doc : record.getDocuments()) {
            try {
                documents.add(doc.available() ? doc.withBody(preview(scope, record, doc)) : doc);
            } catch (ServiceUnavailableException unavailable) {
                if (!"EMR-PHIS-UNAVAILABLE".equals(unavailable.getCode())) throw unavailable;
                documents.add(doc);
            }
        }
        return record.withDocuments(documents);
    }

    String preview(Scope scope, Admission record, Document doc) {
        Connection c = connection.apply(scope);
        JsonNode data = client.getMedContentLook(c.cookies, c.tenant, doc.getSourceId());
        verifyScope(c, data);
        checkPatient(record.getPatientId(), data);
        checkEcho(data, "idHospital", record.getAdmissionId());
        checkEcho(data, "idAdsn", record.getAdmissionId());
        if (!doc.getSourceId().equals(required(data, "idMedrecdoc"))) throw incomplete();
        JsonNode html = data.path("htmlContent");
        return PhisContentNormalizer.inpatientText(html.textValue());
    }

    private void verifyScope(Connection c, JsonNode row) {
        checkEcho(row, "idOrg", c.org);
        checkEcho(row, "idTet", c.tenant);
        checkEcho(row, "idApp", PhisEmrClient.ID_APP_INPATIENT);
    }

    private String checkPatient(String patient, JsonNode row) {
        if (patient != null) checkEcho(row, "idPatient", patient);
        return patient == null ? field(row, "idPatient") : patient;
    }

    private void checkEcho(JsonNode row, String key, String expected) {
        if (row.hasNonNull(key) && !expected.equals(required(row, key))) throw incomplete();
    }

    private String required(JsonNode row, String key) {
        String value = field(row, key);
        if (value == null) throw incomplete();
        return value;
    }

    private String field(JsonNode row, String key) {
        String value = row.path(key).asText(null);
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private ServiceUnavailableException incomplete() {
        return new ServiceUnavailableException("IPQC_DIRECTORY", "住院目录不完整或文书归属无法核实，请刷新后重试");
    }
}
