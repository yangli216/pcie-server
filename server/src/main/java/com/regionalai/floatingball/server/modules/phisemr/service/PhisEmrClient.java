package com.regionalai.floatingball.server.modules.phisemr.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpCookieJar;
import com.regionalai.floatingball.server.modules.phisemr.model.PhisEmrRecord;
import com.regionalai.floatingball.server.modules.phisemr.model.PhisRecordStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Component
public class PhisEmrClient {

    private static final String HISTORY_SERVICE = "otms.emr.rpcHistoryRecordService";
    private static final String HISTORY_METHOD = "queryHistoryRecord";
    private static final String DOCTORS_METHOD = "getInitDataUser";
    private static final String CONTENT_SERVICE = "otms.mb.rpcElectronicMedicalRecordWritingService";
    private static final String CONTENT_METHOD = "getMedContentPreview";
    static final String ADAPTER = "phis.aiAdapterService";
    static final String VISITS = "queryHosVisitHistory";
    private static final String DIRECTORY = "getLookMedList";
    private static final String CONTENT = "getMedContentLook";
    public static final String ID_APP_INPATIENT = "41";
    private static final String ID_APP_OUTPATIENT = "42";
    private static final int UPSTREAM_PAGE_SIZE = 50;

    @FunctionalInterface
    public interface Transport {
        JsonNode exchange(String serviceId, ArrayNode rpc, BbpCookieJar cookies);
    }

    private final ObjectMapper objectMapper;
    private final Transport transport;
    private final PhisContentNormalizer normalizer;

    public PhisEmrClient(ObjectMapper mapper, Transport transport, PhisContentNormalizer normalizer) {
        this.objectMapper = mapper;
        this.transport = transport;
        this.normalizer = normalizer;
    }

    public ListPage list(BbpCookieJar cookies,
                         LocalDate dateFrom,
                         LocalDate dateTo,
                         String patientName,
                         String idCard,
                         String insertUser,
                         String hisOrgId,
                         int pageNum,
                         int pageSize) {
        return list(cookies, dateFrom, dateTo, patientName, idCard, insertUser, hisOrgId, pageNum, pageSize, "all");
    }

    public ListPage list(BbpCookieJar cookies, LocalDate dateFrom, LocalDate dateTo,
                         String patientName, String idCard, String insertUser, String hisOrgId,
                         int pageNum, int pageSize, String recordStatus) {
        PhisRecordStatus status = PhisRecordStatus.filter(recordStatus);
        JsonNode data = history(cookies, hisOrgId, pageNum, pageSize,
            dateFrom, dateTo, patientName, idCard, insertUser, status);
        List<PhisEmrRecord> records = new ArrayList<PhisEmrRecord>();
        for (JsonNode item : data.path("list")) {
            PhisEmrRecord record = mapRecord(item);
            if (status != null && !status.getValue().equals(record.getRecordStatus())) {
                throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 返回的病历状态与筛选条件不一致");
            }
            records.add(record);
        }
        ListPage page = new ListPage();
        page.setRecords(records);
        page.setTotal(data.path("total").asInt());
        return page;
    }

    private JsonNode history(BbpCookieJar cookies, String hisOrgId,
                             int pageNum, int pageSize, LocalDate dateFrom, LocalDate dateTo,
                             String patientName, String idCard, String insertUser, PhisRecordStatus status) {
        if (!StringUtils.hasText(hisOrgId) || pageNum < 1) {
            throw new BusinessException("EMR-QC-400", "请核对病历查询范围");
        }
        ObjectNode param = objectMapper.createObjectNode();
        param.put("idApp", ID_APP_OUTPATIENT);
        param.put("idHospital", "");
        param.put("userType", "0");
        param.put("idArchives", "");
        param.put("insertDept", "");
        param.put("beginDate", dateFrom == null ? "" : dateFrom.toString());
        param.put("endDate", dateTo == null ? "" : dateTo.toString());
        param.put("fgCheck", status == null ? "" : status.getUpstream());
        param.put("insertUser", text(insertUser));
        param.put("name", text(patientName));
        param.put("idCard", text(idCard));
        param.put("pageNum", pageNum);
        param.put("pageSize", pageSize > 0 ? pageSize : UPSTREAM_PAGE_SIZE);
        param.putArray("deptIdList");
        param.putArray("userIdList");
        param.putArray("deptMapList");
        ArrayNode orgIdList = param.putArray("orgIdList");
        if (StringUtils.hasText(hisOrgId)) {
            orgIdList.add(hisOrgId.trim());
        }

        JsonNode data = invoke(HISTORY_SERVICE, HISTORY_METHOD, param, cookies);
        if (data == null || !data.path("list").isArray() || !data.path("total").asText().matches("[0-9]{1,10}")
                || data.path("total").asLong() > Integer.MAX_VALUE) {
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 病历列表返回结构异常");
        }
        return data;
    }

    public JsonNode queryHosVisitHistory(BbpCookieJar cookies, int start, int limit, LocalDate from,
                                         LocalDate to, String name, String inpatientNo, String idAdsn) {
        if (start < 0 || limit < 1 || (from == null) != (to == null) || (from != null && from.isAfter(to))) {
            throw new BusinessException("EMR-QC-400", "请核对住院查询范围");
        }
        ObjectNode condition = objectMapper.createObjectNode().put("start", start).put("limit", limit);
        ObjectNode params = condition.putObject("params");
        if (StringUtils.hasText(idAdsn)) params.put("idAdsn", idAdsn.trim());
        if (StringUtils.hasText(name)) params.put("naPi", name.trim());
        if (StringUtils.hasText(inpatientNo)) params.put("cdHos", inpatientNo.trim());
        if (from != null) params.putArray("dtInHos").add(from + " 00:00:00").add(to + " 23:59:59");
        JsonNode page = invoke(ADAPTER, VISITS, condition, cookies);
        if (page == null || !page.path("items").isArray() || !page.path("total").canConvertToInt()
            || !page.path("total").isIntegralNumber() || page.path("total").asInt() < 0) {
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 住院分页结构异常");
        }
        return page;
    }

    public JsonNode getLookMedList(BbpCookieJar cookies, String tenant, String idAdsn) {
        ObjectNode param = inpatientParam(tenant, "idHospital", idAdsn);
        JsonNode rows = invoke(ADAPTER, DIRECTORY, param, cookies);
        if (rows == null || !rows.isArray()) {
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 住院文书目录结构异常");
        }
        return rows;
    }

    public JsonNode getMedContentLook(BbpCookieJar cookies, String tenant, String idMedrecdoc) {
        ObjectNode param = inpatientParam(tenant, "idMedrecdoc", idMedrecdoc).put("courseShow", "0");
        JsonNode data = invoke(ADAPTER, CONTENT, param, cookies);
        if (data == null || !data.isObject()) {
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 住院文书正文结构异常");
        }
        return data;
    }

    private ObjectNode inpatientParam(String tenant, String key, String id) {
        if (!StringUtils.hasText(tenant) || !StringUtils.hasText(id)) {
            throw new BusinessException("EMR-QC-400", "请核对住院文书查询范围");
        }
        return objectMapper.createObjectNode().put("idApp", ID_APP_INPATIENT).put("idTet", tenant).put(key, id);
    }

    public JsonNode detail(BbpCookieJar cookies, String idMedrecdoc) {
        if (!StringUtils.hasText(idMedrecdoc)) {
            throw new BusinessException("EMR-QC-400", "请核对病历预览范围");
        }
        ObjectNode param = objectMapper.createObjectNode();
        param.put("idMedrecdoc", idMedrecdoc);
        param.put("idApp", ID_APP_OUTPATIENT);
        param.put("printType", "1");
        JsonNode data = invoke(CONTENT_SERVICE, CONTENT_METHOD, param, cookies);
        if (data == null || !data.hasNonNull("xmlContent")) {
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 病历详情返回结构异常");
        }
        return data;
    }

    public JsonNode doctorCandidates(BbpCookieJar cookies) {
        ObjectNode param = objectMapper.createObjectNode();
        param.put("userType", "0");
        param.put("keyWord", "");
        JsonNode data = invoke(HISTORY_SERVICE, DOCTORS_METHOD, param, cookies);
        if (data == null || !data.isArray()) {
            throw new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "PHIS 医生目录返回结构异常");
        }
        return data;
    }

    private JsonNode invoke(String serviceId, String method, ObjectNode param, BbpCookieJar cookies) {
        requireReadMethod(serviceId, method);
        ArrayNode rpc = objectMapper.createArrayNode().add(method);
        rpc.addArray().add(param);
        return transport.exchange(serviceId, rpc, cookies);
    }

    static void requireReadMethod(String serviceId, String method) {
        if (!(HISTORY_SERVICE.equals(serviceId) && (HISTORY_METHOD.equals(method) || DOCTORS_METHOD.equals(method)))
            && !(CONTENT_SERVICE.equals(serviceId) && CONTENT_METHOD.equals(method))
            && !(ADAPTER.equals(serviceId) && (VISITS.equals(method) || DIRECTORY.equals(method) || CONTENT.equals(method)))) {
            throw new BusinessException("EMR-QC-400", "PHIS 服务方法不在允许列表中");
        }
    }

    private PhisEmrRecord mapRecord(JsonNode item) {
        PhisEmrRecord record = new PhisEmrRecord();
        record.setIdMedrecdoc(value(item, "idMedrecdoc"));
        record.setRecordStatus(PhisRecordStatus.fromUpstream(item.get("fgCheck")).getValue());
        record.setIdTep(value(item, "idTep"));
        record.setTemplateName(value(item, "naMed"));
        record.setPatientName(value(item, "name"));
        record.setGenderCode(value(item, "sex"));
        record.setIdCard(value(item, "idCard"));
        record.setIdArchives(value(item, "idArchives"));
        record.setDoctorName(value(item, "insertUser"));
        record.setDoctorUserId(value(item, "insertUser"));
        record.setDeptName(value(item, "insertDept"));
        record.setHisOrgId(value(item, "idOrg"));
        record.setVisitTime(normalizer.parseDateTime(value(item, "titleTime")));
        record.setCreateTime(normalizer.parseDateTime(value(item, "createTime")));
        record.setUpdateTime(normalizer.parseDateTime(value(item, "updateTime")));
        return record;
    }

    private String value(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText();
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private String text(String value) {
        return StringUtils.hasText(value) ? value.trim() : "";
    }

    public static class ListPage {
        private List<PhisEmrRecord> records;
        private int total;

        public List<PhisEmrRecord> getRecords() {
            return records;
        }

        public void setRecords(List<PhisEmrRecord> records) {
            this.records = records;
        }

        public int getTotal() {
            return total;
        }

        public void setTotal(int total) {
            this.total = total;
        }
    }
}
