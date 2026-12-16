package com.regionalai.floatingball.server.modules.emrqc.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ForbiddenException;
import com.regionalai.floatingball.server.common.exception.NotFoundException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpDirectoryService;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpOrganizationView;
import com.regionalai.floatingball.server.modules.auth.dto.AdminCurrentUser;
import com.regionalai.floatingball.server.modules.emrqc.config.EmrQcProperties;
import com.regionalai.floatingball.server.modules.emrqc.dto.*;
import com.regionalai.floatingball.server.modules.emrqc.entity.AiEmrQcRecord;
import com.regionalai.floatingball.server.modules.emrqc.mapper.AiEmrQcRecordMapper;
import com.regionalai.floatingball.server.modules.org.entity.AiOrg;
import com.regionalai.floatingball.server.modules.org.mapper.AiOrgMapper;
import com.regionalai.floatingball.server.modules.region.entity.AiRegion;
import com.regionalai.floatingball.server.modules.region.mapper.AiRegionMapper;
import com.regionalai.floatingball.server.modules.phisemr.model.PhisEmrRecord;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisRecordCache;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisSessionScope;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;

@Service
public class EmrQcLogService {
    private final AiEmrQcRecordMapper records;
    private final AiOrgMapper orgs;
    private final AiRegionMapper regions;
    private final BbpDirectoryService directory;
    private final PhisSessionScope sessions;
    private final PhisRecordCache allowlist;
    private final EmrQcSchemaService schema;
    private final EmrQcProperties properties;
    private final EmrQcService qcService;

    public EmrQcLogService(AiEmrQcRecordMapper records, AiOrgMapper orgs, AiRegionMapper regions,
                           BbpDirectoryService directory, PhisSessionScope sessions, PhisRecordCache allowlist,
                           EmrQcSchemaService schema, EmrQcProperties properties, EmrQcService qcService) {
        this.records = records; this.orgs = orgs; this.regions = regions; this.directory = directory;
        this.sessions = sessions; this.allowlist = allowlist; this.schema = schema;
        this.properties = properties; this.qcService = qcService;
    }

    private PhisSessionScope.Scope requireAccess(AdminCurrentUser user) {
        if (user == null || !"BBP".equals(user.getAuthProvider()) || user.getRoles() == null
                || !(user.getRoles().contains("SYSTEM_ADMIN") || user.getRoles().contains("ORG_ADMIN")
                    || user.getRoles().contains("EMR_QC_REVIEWER"))) {
            throw new ForbiddenException("AUTH-403", "当前账号未获得门诊病历质控权限");
        }
        PhisSessionScope.Scope scope = sessions.require(user);
        if (!properties.isEnabled()) throw new ServiceUnavailableException("EMR-QC-DISABLED", "门诊病历质控功能未启用");
        schema.requireReady();
        return scope;
    }

    private String sessionKey(AdminCurrentUser user) { return "emr-qc-log:" + user.getAuthSessionId(); }

    public PageResponse<EmrQcLogRecordVO> list(AdminCurrentUser user, EmrQcLogQuery request) {
        PhisSessionScope.Scope scope = requireAccess(user);
        // Invalidate the old page even if validation, directory lookup or SQL fails.
        allowlist.removeSession(sessionKey(user));
        QueryWrapper<AiEmrQcRecord> query = query(request);
        restrict(query, user, scope);
        Page<AiEmrQcRecord> page = records.selectPage(new Page<>(request.getCurrent(), request.getSize()), query);
        List<EmrQcLogOrgVO> options = orgOptions(page.getRecords(), user);
        List<EmrQcLogRecordVO> views = new ArrayList<>();
        List<PhisEmrRecord> permitted = new ArrayList<>();
        for (int i = 0; i < page.getRecords().size(); i++) {
            AiEmrQcRecord entity = page.getRecords().get(i);
            EmrQcLogRecordVO view = new EmrQcLogRecordVO();
            BeanUtils.copyProperties(qcService.toRecordVO(qcService.snapshotRecord(entity), entity), view);
            BeanUtils.copyProperties(options.get(i), view);
            view.setIdQcRecord(entity.getIdQcRecord());
            view.setAge(entity.getPatientAge());
            view.setSnapshot(true); view.setStale(true); view.setQcStatus("snapshot_unverified");
            view.setSnapshotIncomplete(!Integer.valueOf(1).equals(entity.getSnapshotComplete()));
            if (view.isSnapshotIncomplete()) {
                view.setPatientName(entity.getPatientNameMasked());
                view.setIdCardMasked(entity.getIdCardMasked());
            } else {
                // Store only unique log IDs, never add a cross-org document to the clinical cache.
                PhisEmrRecord key = new PhisEmrRecord(); key.setIdMedrecdoc(entity.getIdQcRecord()); permitted.add(key);
            }
            views.add(view);
        }
        allowlist.putAll(sessionKey(user), permitted);
        return new PageResponse<>(page.getCurrent(), page.getSize(), page.getTotal(), views);
    }

    public List<EmrQcLogOrgVO> options(AdminCurrentUser user) {
        PhisSessionScope.Scope scope = requireAccess(user);
        QueryWrapper<AiEmrQcRecord> filter = new QueryWrapper<AiEmrQcRecord>()
            .select("id_org", "his_org_id").isNotNull("analyzed_at");
        restrict(filter, user, scope);
        List<AiEmrQcRecord> pairs = records.selectList(filter.groupBy("id_org", "his_org_id").orderByAsc("id_org", "his_org_id"));
        return orgOptions(pairs, user);
    }

    public EmrQcDetailVO detail(AdminCurrentUser user, String id, String requestId) {
        PhisSessionScope.Scope scope = requireAccess(user);
        if (!StringUtils.hasText(id) || allowlist.get(sessionKey(user), id) == null) throw missing();
        AiEmrQcRecord entity = records.selectById(id);
        if (entity == null || entity.getAnalyzedAt() == null || !Integer.valueOf(1).equals(entity.getSnapshotComplete())) throw missing();
        if (!isSystem(user) && (!ownOrg(user, scope).equals(entity.getIdOrg())
                || !scope.getHisOrgId().trim().equals(entity.getHisOrgId()))) throw missing();
        // The organization comes from the authorized persisted record, never a detail parameter.
        return qcService.logDetail(new EmrQcContext(user, scope, entity.getIdOrg(), requestId), entity);
    }

    private boolean isSystem(AdminCurrentUser user) {
        return user.getRoles().contains("SYSTEM_ADMIN");
    }

    private String ownOrg(AdminCurrentUser user, PhisSessionScope.Scope scope) {
        if (!StringUtils.hasText(user.getBbpOrgId()) || !StringUtils.hasText(scope.getHisOrgId())
                || !user.getBbpOrgId().trim().equals(user.getIdOrg())) {
            throw new ForbiddenException("AUTH-403", "当前会话机构信息不完整或不一致");
        }
        return user.getBbpOrgId().trim();
    }

    private void restrict(QueryWrapper<AiEmrQcRecord> query, AdminCurrentUser user, PhisSessionScope.Scope scope) {
        if (!isSystem(user)) query.eq("id_org", ownOrg(user, scope)).eq("his_org_id", scope.getHisOrgId().trim());
    }

    private NotFoundException missing() {
        return new NotFoundException("EMR-RECORD-NOT-FOUND", "病历不存在或不在当前日志查询范围内，请重新查询");
    }

    QueryWrapper<AiEmrQcRecord> query(EmrQcLogQuery q) {
        if (q == null || q.getCurrent() < 1 || q.getCurrent() > Integer.MAX_VALUE
                || !Arrays.asList(10L, 20L, 50L, 100L).contains(q.getSize())) throw invalid("分页参数不合法");
        LocalDate from; LocalDate to;
        String dateFrom = text(q.getDateFrom(), 10); String dateTo = text(q.getDateTo(), 10);
        if ((dateFrom == null) != (dateTo == null)) throw invalid("起止日期必须成对填写");
        try {
            from = dateFrom == null ? LocalDate.now().minusDays(6) : LocalDate.parse(dateFrom);
            to = dateTo == null ? LocalDate.now() : LocalDate.parse(dateTo);
        } catch (DateTimeParseException ex) { throw invalid("日期区间不合法"); }
        if (from.getYear() < 1 || from.isAfter(to) || to.isAfter(from.plusYears(1)) || to.getYear() >= 9999) throw invalid("日期区间不合法，最多一个日历年");
        if ((q.getScoreMin() != null && (q.getScoreMin() < 0 || q.getScoreMin() > 100))
                || (q.getScoreMax() != null && (q.getScoreMax() < 0 || q.getScoreMax() > 100))
                || (q.getScoreMin() != null && q.getScoreMax() != null && q.getScoreMin() > q.getScoreMax())) throw invalid("总分区间应为0–100的整数，且下限不大于上限");
        String state = text(q.getQcStatus(), 32);
        if (state != null && !"all".equals(state) && !"analyzed".equals(state)) throw invalid("质控状态不合法");
        QueryWrapper<AiEmrQcRecord> result = new QueryWrapper<AiEmrQcRecord>()
            .isNotNull("analyzed_at").ge("analyzed_at", from.atStartOfDay()).lt("analyzed_at", to.plusDays(1).atStartOfDay());
        if (q.getScoreMin() != null) result.ge("score", q.getScoreMin());
        if (q.getScoreMax() != null) result.le("score", q.getScoreMax());
        String org = text(q.getIdOrg(), 128); String his = text(q.getHisOrgId(), 128);
        String region = text(q.getIdRegion(), 128); String name = text(q.getPatientName(), 64);
        if (org != null) result.eq("id_org", org);
        if (his != null) result.eq("his_org_id", his);
        if (region != null) result.apply("id_org IN (SELECT id_org FROM c_ai_org WHERE id_region = {0})", region);
        if (name != null) {
            // SQL-standard ESCAPE clause is supported by Oracle and GaussDB.
            String literal = name.replace("!", "!!").replace("%", "!%").replace("_", "!_");
            result.apply("patient_name LIKE {0} ESCAPE '!'", "%" + literal + "%");
        }
        return result.orderByDesc("analyzed_at", "id_qc_record");
    }

    private List<EmrQcLogOrgVO> orgOptions(List<AiEmrQcRecord> rows, AdminCurrentUser user) {
        if (rows.isEmpty()) return Collections.emptyList();
        Map<String, AiOrg> local = new HashMap<>();
        for (AiOrg org : orgs.selectList(new QueryWrapper<AiOrg>())) local.put(org.getIdOrg(), org);
        Map<String, String> regionNames = new HashMap<>();
        for (AiRegion region : regions.selectList(new QueryWrapper<AiRegion>())) regionNames.put(region.getIdRegion(), region.getNaRegion());
        List<BbpOrganizationView> upstream = directory.organizations(user);
        List<EmrQcLogOrgVO> options = new ArrayList<>();
        for (AiEmrQcRecord row : rows) {
            EmrQcLogOrgVO vo = new EmrQcLogOrgVO(); vo.setIdOrg(row.getIdOrg()); vo.setHisOrgId(row.getHisOrgId());
            AiOrg org = local.get(row.getIdOrg());
            String display = row.getHisOrgId();
            Set<String> names = new HashSet<>();
            if (StringUtils.hasText(display)) for (BbpOrganizationView item : upstream) {
                if (display.equals(item.getId()) || display.equals(item.getOrgId()) || display.equals(item.getCode())) {
                    if (StringUtils.hasText(item.getName())) names.add(item.getName());
                }
            }
            if (names.size() == 1) display = names.iterator().next();
            if (!StringUtils.hasText(display)) display = org == null ? row.getIdOrg() : org.getNaOrg();
            vo.setOrgName(display);
            if (org != null) { vo.setIdRegion(org.getIdRegion()); vo.setRegionName(regionNames.get(org.getIdRegion())); }
            options.add(vo);
        }
        return options;
    }

    private String text(String value, int max) {
        if (!StringUtils.hasText(value)) return null;
        String normalized = value.trim();
        if (normalized.length() > max) throw invalid("筛选条件长度超出限制");
        return normalized;
    }
    private BusinessException invalid(String message) { return new BusinessException("EMR-QC-400", message); }
}
