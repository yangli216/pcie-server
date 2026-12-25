package com.regionalai.floatingball.server.modules.emrqc.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.exception.*;
import com.regionalai.floatingball.server.modules.auth.bbp.*;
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
import com.regionalai.floatingball.server.modules.phisemr.service.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EmrQcLogServiceTest {
    private final AiEmrQcRecordMapper records = mock(AiEmrQcRecordMapper.class);
    private final AiOrgMapper orgs = mock(AiOrgMapper.class);
    private final AiRegionMapper regions = mock(AiRegionMapper.class);
    private final BbpDirectoryService directory = mock(BbpDirectoryService.class);
    private final EmrQcAccess sessions = mock(EmrQcAccess.class);
    private final PhisRecordCache cache = new PhisRecordCache();
    private final EmrQcSchemaService schema = mock(EmrQcSchemaService.class);
    private final EmrQcService qc = mock(EmrQcService.class);
    private final EmrQcProperties properties = new EmrQcProperties();
    private EmrQcLogService service;
    private AdminCurrentUser user;
    @BeforeEach void setup() {
        properties.setEnabled(true);
        service = new EmrQcLogService(records, orgs, regions, directory, sessions, cache, schema, properties, qc);
        user = new AdminCurrentUser(); user.setAuthProvider("BBP"); user.setRoles(Collections.singletonList("SYSTEM_ADMIN")); user.setAuthSessionId("s1"); user.setBbpTenantId("T1");
        when(sessions.require(any())).thenReturn(new EmrQcAccess.Scope());
        when(orgs.selectList(any())).thenReturn(Collections.emptyList());
        when(regions.selectList(any())).thenReturn(Collections.emptyList());
        when(directory.organizations(any())).thenReturn(Collections.emptyList());
        when(qc.snapshotRecord(any())).thenReturn(new PhisEmrRecord());
        when(qc.toRecordVO(any(), any())).thenReturn(new EmrQcRecordVO());
    }
    @Test void rejectsUnauthorizedRolesBeforeReadingAnything() {
        for (List<String> roles : Arrays.asList(Collections.<String>emptyList(), Arrays.asList("ORG_ANALYST"), Arrays.asList("OTHER"))) {
            user.setRoles(roles);
            assertThrows(ForbiddenException.class, () -> service.list(user, query()));
            assertThrows(ForbiddenException.class, () -> service.options(user));
            assertThrows(ForbiddenException.class, () -> service.detail(user, "R1", "req"));
        }
        user.setAuthProvider("LOCAL"); user.setRoles(Arrays.asList("SYSTEM_ADMIN"));
        assertThrows(ForbiddenException.class, () -> service.list(user, query()));
        verifyNoInteractions(records, qc, schema);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ORG_ADMIN", "EMR_QC_REVIEWER"})
    void institutionUsersAreBoundToBothTrustedKeysForQueriesOptionsAndDetail(String role) {
        user.setRoles(Collections.singletonList(role)); user.setIdOrg("O1"); user.setBbpOrgId("O1");
        EmrQcAccess.Scope scope = new EmrQcAccess.Scope(); scope.setHisOrgId("H1");
        when(sessions.require(user)).thenReturn(scope);
        AiEmrQcRecord own = row("Q1", "O1", "H1");
        when(records.selectPage(any(Page.class), any())).thenReturn(page(own));
        service.list(user, query());
        org.mockito.ArgumentCaptor<QueryWrapper> listFilter = org.mockito.ArgumentCaptor.forClass(QueryWrapper.class);
        verify(records, atLeastOnce()).selectPage(any(Page.class), listFilter.capture());
        QueryWrapper list = listFilter.getValue(); assertThat(list.getSqlSegment()).contains("id_org =", "his_org_id =");
        assertThat(list.getParamNameValuePairs().values()).contains("T1", "O1", "H1");
        when(records.selectList(any())).thenReturn(Collections.emptyList()); service.options(user);
        org.mockito.ArgumentCaptor<QueryWrapper> optionsFilter = org.mockito.ArgumentCaptor.forClass(QueryWrapper.class);
        verify(records, atLeastOnce()).selectList(optionsFilter.capture());
        QueryWrapper options = optionsFilter.getValue(); options.getSqlSegment();
        assertThat(options.getParamNameValuePairs().values()).contains("T1", "O1", "H1");
        when(records.selectById("Q1")).thenReturn(own); service.detail(user, "Q1", "req");
        own.setHisOrgId("H2"); assertThrows(NotFoundException.class, () -> service.detail(user, "Q1", "req"));
        own.setHisOrgId("H1"); own.setIdOrg("O2"); assertThrows(NotFoundException.class, () -> service.detail(user, "Q1", "req"));
        user.setBbpOrgId(null); assertThrows(ForbiddenException.class, () -> service.options(user));
        user.setBbpOrgId("O1"); scope.setHisOrgId(null); assertThrows(ForbiddenException.class, () -> service.list(user, query()));
    }
    @Test void expiredSessionAndDisabledFeatureFailBeforeSql() {
        when(sessions.require(user)).thenThrow(new ConflictException("EMR-PHIS-SESSION", "请重新登录"));
        assertEquals("EMR-PHIS-SESSION", assertThrows(ConflictException.class, () -> service.list(user, query())).getCode());
        doReturn(new EmrQcAccess.Scope()).when(sessions).require(user); properties.setEnabled(false);
        assertThrows(ServiceUnavailableException.class, () -> service.options(user)); verifyNoInteractions(records);
    }
    @Test void validatesDatesScoresStatusAndPagination() {
        for (String[] dates : new String[][] {{"2026-11-10", "2026-11-01"}, {"2026-02-29", "2026-03-01"}, {"2025-01-01", "2026-01-02"}, {"2026-11-01", null}}) {
            EmrQcLogQuery q = query(); q.setDateFrom(dates[0]); q.setDateTo(dates[1]); assertThrows(BusinessException.class, () -> service.query(q));
        }
        for (int[] scores : new int[][] {{-1, 100}, {80, 101}, {81, 80}}) {
            EmrQcLogQuery q = query(); q.setScoreMin(scores[0]); q.setScoreMax(scores[1]); assertThrows(BusinessException.class, () -> service.query(q));
        }
        EmrQcLogQuery q = query(); q.setQcStatus("stale"); assertThrows(BusinessException.class, () -> service.query(q));
        q.setQcStatus("all"); q.setCurrent(0); assertThrows(BusinessException.class, () -> service.query(q));
        q.setCurrent(1); q.setSize(1000); assertThrows(BusinessException.class, () -> service.query(q));
        q.setSize(10); q.setScoreMin(0); q.setScoreMax(100); assertNotNull(service.query(q));
    }
    @Test void queryBindsInclusiveBoundariesAndLiteralNameAndStableTieBreaker() {
        EmrQcLogQuery q = query(); q.setDateFrom("2026-11-01"); q.setDateTo("2026-11-10"); q.setScoreMin(80); q.setScoreMax(100);
        q.setIdOrg("O1"); q.setHisOrgId("H1"); q.setIdRegion("R' OR 1=1--"); q.setPatientName("测试_%!");
        QueryWrapper<AiEmrQcRecord> wrapper = service.query(q);
        String sql = wrapper.getSqlSegment();
        assertThat(sql).contains("analyzed_at >=", "analyzed_at <", "score >=", "score <=", "id_org =", "his_org_id =", "id_region =", "ESCAPE '!'", "ORDER BY analyzed_at DESC,id_qc_record DESC").doesNotContain("OR 1=1");
        assertThat(wrapper.getParamNameValuePairs().values()).contains(LocalDateTime.of(2026,11,1,0,0), LocalDateTime.of(2026,11,11,0,0), 80, 100, "O1", "H1", "R' OR 1=1--", "%测试!_!%!!%");
    }
    @Test void logAllowlistIsSeparateAndUniqueRecordIdsCannotBeGuessedOrReusedAcrossSessions() {
        AiEmrQcRecord a = row("Q1", "O1", "H1"); AiEmrQcRecord b = row("Q2", "O2", "H2");
        when(records.selectPage(any(Page.class), any())).thenReturn(page(a, b));
        PageResponse<EmrQcLogRecordVO> result = service.list(user, query());
        assertEquals(2, result.getTotal()); assertEquals("snapshot_unverified", result.getRecords().get(0).getQcStatus());
        assertNull(cache.get("s1", "same-document"));
        assertThrows(NotFoundException.class, () -> service.detail(user, "not-listed", "req"));
        when(records.selectById("Q2")).thenReturn(b);
        service.detail(user, "Q2", "req");
        verify(qc).logDetail(argThat(c -> "O2".equals(c.getIdOrg()) && c.getUser() == user), same(b));
        b.setTenantId("T2");
        assertThrows(NotFoundException.class, () -> service.detail(user, "Q2", "req"));
        b.setTenantId("T1");
        user.setAuthSessionId("other-session"); assertThrows(NotFoundException.class, () -> service.detail(user, "Q2", "req"));
    }
    @Test void aFailedNewQueryAndIncompleteSnapshotsDoNotGrantDetailAccess() {
        AiEmrQcRecord row = row("Q1", "O1", "H1"); when(records.selectPage(any(Page.class), any())).thenReturn(page(row));
        service.list(user, query());
        EmrQcLogQuery invalid = query(); invalid.setScoreMin(101);
        assertThrows(BusinessException.class, () -> service.list(user, invalid));
        assertThrows(NotFoundException.class, () -> service.detail(user, "Q1", "req"));
        row.setSnapshotComplete(0); assertTrue(service.list(user, query()).getRecords().get(0).isSnapshotIncomplete());
        assertThrows(NotFoundException.class, () -> service.detail(user, "Q1", "req"));
        verify(qc, never()).logDetail(any(), any());
    }
    @Test void regionAndInstitutionLabelsUseSeparateTrustedKeysAndDoNotGuessMissingRegions() {
        AiOrg local = new AiOrg(); local.setIdOrg("O1"); local.setIdRegion("R1"); local.setNaOrg("平台机构");
        AiRegion region = new AiRegion(); region.setIdRegion("R1"); region.setNaRegion("测试区域");
        BbpOrganizationView his = new BbpOrganizationView(); his.setId("BBP1"); his.setCode("H1"); his.setName("测试医院");
        when(orgs.selectList(any())).thenReturn(Arrays.asList(local)); when(regions.selectList(any())).thenReturn(Arrays.asList(region)); when(directory.organizations(user)).thenReturn(Arrays.asList(his));
        when(records.selectList(any())).thenReturn(Arrays.asList(row("Q1", "O1", "H1"), row("Q2", "missing", "unknown")));
        List<EmrQcLogOrgVO> options = service.options(user);
        assertEquals("测试医院", options.get(0).getOrgName()); assertEquals("R1", options.get(0).getIdRegion());
        assertNull(options.get(1).getIdRegion()); assertEquals("unknown", options.get(1).getOrgName());
    }
    @Test void upstreamDetailFailureIsNotConvertedToAnEmptySuccess() {
        AiEmrQcRecord row = row("Q1", "O1", "H1"); when(records.selectPage(any(Page.class), any())).thenReturn(page(row)); service.list(user, query());
        when(records.selectById("Q1")).thenReturn(row);
        when(qc.logDetail(any(), any())).thenThrow(new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "上游不可用"));
        assertThrows(ServiceUnavailableException.class, () -> service.detail(user, "Q1", "req"));
    }
    private EmrQcLogQuery query() { return new EmrQcLogQuery(); }
    private AiEmrQcRecord row(String id, String org, String his) {
        AiEmrQcRecord row = new AiEmrQcRecord(); row.setTenantId("T1"); row.setIdQcRecord(id); row.setIdOrg(org); row.setHisOrgId(his); row.setIdMedrecdoc("same-document"); row.setSnapshotComplete(1); row.setAnalyzedAt(LocalDateTime.now()); return row;
    }
    private Page<AiEmrQcRecord> page(AiEmrQcRecord... rows) { Page<AiEmrQcRecord> page = new Page<>(1, 10); page.setRecords(Arrays.asList(rows)); page.setTotal(rows.length); return page; }
}
