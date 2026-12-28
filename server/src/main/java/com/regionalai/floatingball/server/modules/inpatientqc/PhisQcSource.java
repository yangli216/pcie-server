package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.databind.JsonNode;
import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.common.outbound.OutboundSecurityService.RateLimitException;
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
import java.time.MonthDay;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Live read-only PHIS gateway. Every upstream read revalidates the original session. */
class PhisQcSource implements QcSource {
    private static final Pattern TITLE_PREFIX = Pattern.compile(
        "^([0-9]{2})\\.([0-9]{2})\\h+(?:[01][0-9]|2[0-3]):[0-5][0-9]\\h+");
    private final PhisEmrClient client;
    private final Function<Scope, Connection> connection;

    static final class Connection {
        final BbpCookieJar cookies;
        final String hisOrgId;
        final String tenant;

        Connection(BbpCookieJar cookies, String hisOrgId, String tenant) {
            this.cookies = cookies;
            this.hisOrgId = hisOrgId;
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

    // Only retry local admission to the host budget, never replay an upstream response or error.
    private JsonNode read(Scope scope, Function<Connection, JsonNode> request) {
        try {
            return request.apply(connection.apply(scope));
        } catch (RateLimitException busy) {
            try {
                Thread.sleep(busy.getRetryAfterMillis());
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new BusinessException("住院查询已中断，请重新查询");
            }
            return request.apply(connection.apply(scope));
        }
    }

    @Override
    public PageResponse<Admission> page(Scope scope, Search query) {
        long start = (query.getCurrent() - 1L) * query.getSize();
        if (start > Integer.MAX_VALUE) throw new BusinessException("请核对住院查询页码");
        JsonNode page = read(scope, session -> client.queryHosVisitHistory(session.cookies, (int) start,
            query.getSize(), query.getFrom(), query.getTo(), query.getName(), query.getInpatientNo(), null));
        Connection c = connection.apply(scope);
        int total = page.get("total").intValue();
        JsonNode items = page.get("items");
        if (items.size() != Math.min(query.getSize(), Math.max(0, total - start))) throw incomplete();
        Set<String> ids = new HashSet<>();
        List<Admission> records = new ArrayList<>();
        for (JsonNode item : items) {
            // History echoes the BBP primary key, documents echo the HIS code.
            verifyScope(item, c.tenant, scope.getOrg());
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
        JsonNode page = read(scope, session -> client.queryHosVisitHistory(session.cookies, 0, 1,
            null, null, null, null, id));
        Connection c = connection.apply(scope);
        int total = page.get("total").intValue();
        JsonNode items = page.get("items");
        if (total == 0 && items.isEmpty()) throw new BusinessException("未找到本机构住院记录");
        if (total != 1 || items.size() != 1 || !id.equals(required(items.get(0), "idAdsn"))) throw incomplete();
        verifyScope(items.get(0), c.tenant, scope.getOrg());
        return withDirectory(scope, admission(items.get(0)));
    }

    @Override
    public Admission withDirectory(Scope scope, Admission record) {
        String id = record.getAdmissionId();
        JsonNode rows = read(scope, session -> client.getLookMedList(session.cookies, session.tenant, id));
        Connection c = connection.apply(scope);
        String patient = record.getPatientId();
        Set<String> ids = new HashSet<>();
        List<Document> docs = new ArrayList<>();
        boolean separate = record.isSeparate();
        for (JsonNode row : rows) {
            verifyScope(row, c.tenant, c.hisOrgId);
            if (!id.equals(required(row, "idHospital"))) throw incomplete();
            patient = checkPatient(patient, row);
            String key = required(row, "idMedrecdoc");
            if (!ids.add(key)) throw incomplete();
            String title = Optional.ofNullable(field(row, "naMed")).orElse("未命名文书");
            String type = documentType(title);
            if ("再次入院记录".equals(type) || "再入院记录".equals(type) || "死亡记录".equals(type)
                || "24小时内入出院记录".equals(type) || "24小时内入院死亡记录".equals(type)) separate = true;
            boolean inScope = "入院记录".equals(type) || "首次病程记录".equals(type)
                || "日常病程记录".equals(type) || "出院记录".equals(type);
            String state = !inScope ? "佐证" : "0".equals(field(row, "fgCheck")) ? "草稿" : "已写";
            // titleTime is not a completion time. No upstream version is required.
            docs.add(new Document(key, inScope ? type : title, title, null,
                field(row, "titleTime"), state, null, key, fingerprint(row)));
        }
        return record.withDocuments(docs, patient, separate);
    }

    private String documentType(String title) {
        Matcher prefix = TITLE_PREFIX.matcher(title);
        if (prefix.find()) {
            try {
                // No year is supplied. Allow Feb 29, but never reinterpret an invalid month/day.
                MonthDay.of(Integer.parseInt(prefix.group(1)), Integer.parseInt(prefix.group(2)));
                title = title.substring(prefix.end());
            } catch (DateTimeException invalidDate) {
                return title;
            }
        }
        if ("出院小结".equals(title)) return "出院记录";
        return "首次病程录".equals(title) ? "首次病程记录" : title;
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
        JsonNode data = read(scope, session -> client.getMedContentLook(session.cookies, session.tenant, doc.getSourceId()));
        Connection c = connection.apply(scope);
        verifyScope(data, c.tenant, c.hisOrgId);
        checkPatient(record.getPatientId(), data);
        checkEcho(data, "idHospital", record.getAdmissionId());
        checkEcho(data, "idAdsn", record.getAdmissionId());
        if (!doc.getSourceId().equals(required(data, "idMedrecdoc"))) throw incomplete();
        JsonNode html = data.path("htmlContent");
        return PhisContentNormalizer.inpatientText(html.textValue());
    }

    private void verifyScope(JsonNode row, String tenant, String expectedOrg) {
        checkEcho(row, "idOrg", expectedOrg);
        checkEcho(row, "idTet", tenant);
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
