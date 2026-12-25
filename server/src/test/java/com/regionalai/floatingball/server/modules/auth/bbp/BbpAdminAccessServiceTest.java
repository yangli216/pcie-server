package com.regionalai.floatingball.server.modules.auth.bbp;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.modules.auth.dto.AdminCurrentUser;
import com.regionalai.floatingball.server.modules.auth.dto.BbpAdminAccessUpdateRequest;
import com.regionalai.floatingball.server.modules.auth.dto.BbpAdminAccessView;
import com.regionalai.floatingball.server.modules.auth.dto.BbpRoleView;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BbpAdminAccessServiceTest {

    @Mock
    private BbpAdminGrantMapper grantMapper;

    @Mock
    private BbpAdminGrantSchemaService schemaService;

    @Mock
    private BbpDirectoryService directoryService;

    @Mock
    private BbpAdminAccessAuditService auditService;

    private BbpAdminAccessService service;
    private AdminCurrentUser systemAdmin;

    @BeforeEach
    void setUp() {
        service = new BbpAdminAccessService(grantMapper, schemaService, directoryService,
            new BbpAdminScope(), auditService);
        systemAdmin = new AdminCurrentUser();
        systemAdmin.setIdUser("ADMIN-1");
        systemAdmin.setNaUser("系统管理员");
        systemAdmin.setAuthProvider("BBP");
        systemAdmin.setBbpTenantId("TENANT-A");
        systemAdmin.setRoles(Collections.singletonList("SYSTEM_ADMIN"));
    }

    @Test
    void listShouldMergeDirectoryAndSurfaceOrphanedGrantRisk() {
        BbpPersonView active = person("USER-1", "PERSON-1", "张三", true);
        BbpPersonView inactive = person("USER-2", "PERSON-2", "李四", false);
        BbpAdminGrant activeGrant = grant("GRANT-1", "USER-1", "张三", "1");
        BbpAdminGrant orphanedGrant = grant("GRANT-3", "USER-3", "已移出人员", "1");
        when(directoryService.persons(systemAdmin, "ORG-A")).thenReturn(Arrays.asList(active, inactive));
        when(grantMapper.selectList(any())).thenReturn(Arrays.asList(activeGrant, orphanedGrant));

        List<BbpAdminAccessView> result = service.list(systemAdmin, "ORG-A", "ORG_ADMIN");

        assertEquals(3, result.size());
        assertEquals("USER-3", result.get(0).getBbpUserId());
        assertTrue(result.get(0).isGrantRisk());
        BbpAdminAccessView activeView = result.stream()
            .filter(item -> "USER-1".equals(item.getBbpUserId())).findFirst().orElseThrow(AssertionError::new);
        assertTrue(activeView.isAdminAccessEnabled());
        assertFalse(activeView.isGrantRisk());
        BbpAdminAccessView inactiveView = result.stream()
            .filter(item -> "USER-2".equals(item.getBbpUserId())).findFirst().orElseThrow(AssertionError::new);
        assertFalse(inactiveView.isAdminAccessEnabled());
    }

    @Test
    void grantShouldValidateBbpPersonAndWriteAudit() {
        BbpPersonView person = person("USER-1", "PERSON-1", "张三", true);
        when(directoryService.persons(systemAdmin, "ORG-A")).thenReturn(Collections.singletonList(person));
        when(grantMapper.selectOne(any())).thenReturn(null);
        BbpAdminAccessUpdateRequest request = request("ORG-A", true);

        BbpAdminAccessView result = service.update(systemAdmin, "USER-1", request);

        ArgumentCaptor<BbpAdminGrant> captor = ArgumentCaptor.forClass(BbpAdminGrant.class);
        verify(grantMapper).insert(captor.capture());
        BbpAdminGrant saved = captor.getValue();
        assertEquals("TENANT-A", saved.getTenantId());
        assertEquals("ORG-A", saved.getOrgId());
        assertEquals("USER-1", saved.getBbpUserId());
        assertEquals("ORG_ADMIN", saved.getRoleCode());
        assertEquals("1", saved.getSdStatus());
        assertEquals("D-USER-1", saved.getLoginName());
        verify(auditService).record(systemAdmin, saved, true);
        assertTrue(result.isAdminAccessEnabled());
    }

    @Test
    void grantShouldSupportOrganizationAnalystRole() {
        BbpPersonView person = person("USER-1", "PERSON-1", "张三", true);
        when(directoryService.persons(systemAdmin, "ORG-A")).thenReturn(Collections.singletonList(person));
        when(grantMapper.selectOne(any())).thenReturn(null);
        BbpAdminAccessUpdateRequest request = request("ORG-A", true);
        request.setRoleCode("ORG_ANALYST");

        service.update(systemAdmin, "USER-1", request);

        ArgumentCaptor<BbpAdminGrant> captor = ArgumentCaptor.forClass(BbpAdminGrant.class);
        verify(grantMapper).insert(captor.capture());
        assertEquals("ORG_ANALYST", captor.getValue().getRoleCode());
    }

    @Test
    void grantShouldSupportEmrQualityControlReviewerRole() {
        BbpPersonView person = person("USER-1", "PERSON-1", "张三", true);
        when(directoryService.persons(systemAdmin, "ORG-A")).thenReturn(Collections.singletonList(person));
        when(grantMapper.selectOne(any())).thenReturn(null);
        BbpAdminAccessUpdateRequest request = request("ORG-A", true);
        request.setRoleCode("EMR_QC_REVIEWER");

        service.update(systemAdmin, "USER-1", request);

        ArgumentCaptor<BbpAdminGrant> captor = ArgumentCaptor.forClass(BbpAdminGrant.class);
        verify(grantMapper).insert(captor.capture());
        assertEquals("EMR_QC_REVIEWER", captor.getValue().getRoleCode());
    }

    @Test
    void samePersonCanHoldAndRevokeEachQcGrantIndependently() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), BbpAdminGrant.class);
        Map<String, BbpAdminGrant> saved = new LinkedHashMap<>();
        when(schemaService.isReady()).thenReturn(true);
        when(directoryService.persons(systemAdmin, "ORG-A"))
            .thenReturn(Collections.singletonList(person("USER-1", "PERSON-1", "模拟用户", true)));
        when(grantMapper.selectOne(any())).thenAnswer(call -> {
            LambdaQueryWrapper<BbpAdminGrant> query = call.getArgument(0);
            assertTrue(query.getSqlSegment().contains("role_code"));
            assertTrue(query.getParamNameValuePairs().values().containsAll(Arrays.asList("TENANT-A", "ORG-A", "USER-1")));
            return saved.values().stream().filter(g -> query.getParamNameValuePairs().containsValue(g.getRoleCode()))
                .findFirst().orElse(null);
        });
        when(grantMapper.insert(any())).thenAnswer(call -> {
            BbpAdminGrant row = call.getArgument(0);
            row.setIdGrant("G" + saved.size());
            saved.put(row.getRoleCode(), row);
            return 1;
        });
        when(grantMapper.updateById(any())).thenAnswer(call -> {
            BbpAdminGrant row = call.getArgument(0);
            assertEquals(saved.get(row.getRoleCode()).getIdGrant(), row.getIdGrant());
            saved.put(row.getRoleCode(), row);
            return 1;
        });
        when(grantMapper.selectList(any())).thenAnswer(call -> {
            LambdaQueryWrapper<BbpAdminGrant> query = call.getArgument(0);
            String sql = query.getSqlSegment();
            assertTrue(sql.contains("sd_status"));
            assertFalse(sql.contains("role_code"));
            return saved.values().stream().filter(g -> "1".equals(g.getSdStatus())).collect(Collectors.toList());
        });

        BbpRoleView user = new BbpRoleView();
        user.setTenantId("TENANT-A");
        user.setOrgId("ORG-A");
        user.setUserId("USER-1");
        String ip = BbpAdminAccessService.INPATIENT_QC_REVIEWER;
        String op = BbpAdminAccessService.EMR_QC_REVIEWER;
        changeQcRole(ip, true);
        assertEquals(Collections.singletonList(ip), service.findActiveRoleCodes(user));
        changeQcRole(op, true);
        assertEquals(Arrays.asList(ip, op), service.findActiveRoleCodes(user));
        changeQcRole(ip, false);
        assertEquals(Collections.singletonList(op), service.findActiveRoleCodes(user));
        changeQcRole(ip, true);
        changeQcRole(op, false);
        assertEquals(Collections.singletonList(ip), service.findActiveRoleCodes(user));
        assertEquals(2, saved.size());
        verify(auditService).record(systemAdmin, saved.get(ip), false);
        verify(auditService).record(systemAdmin, saved.get(op), false);
    }

    private void changeQcRole(String role, boolean enabled) {
        BbpAdminAccessUpdateRequest input = request("ORG-A", enabled);
        input.setRoleCode(role);
        BbpAdminAccessView result = service.update(systemAdmin, "USER-1", input);
        assertEquals(role, result.getRoleCode());
        assertEquals(enabled, result.isAdminAccessEnabled());
    }

    @Test
    void grantShouldFailClosedWhenBbpActiveStateIsUnknown() {
        BbpPersonView person = person("USER-1", "PERSON-1", "张三", true);
        person.setActive(null);
        when(directoryService.persons(systemAdmin, "ORG-A")).thenReturn(Collections.singletonList(person));
        when(grantMapper.selectOne(any())).thenReturn(null);

        BusinessException exception = assertThrows(BusinessException.class,
            () -> service.update(systemAdmin, "USER-1", request("ORG-A", true)));

        assertEquals("仅 BBP 明确处于启用状态的人员可以授予 PCIE 后台访问权限", exception.getMessage());
        verify(grantMapper, never()).insert(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ORG_ADMIN", "EMR_QC_REVIEWER", "INPATIENT_QC_REVIEWER"})
    void revokeShouldAllowPersonMissingFromCurrentDirectory(String role) {
        BbpAdminGrant existing = grant("GRANT-1", "USER-1", "张三", "1");
        existing.setRoleCode(role);
        when(grantMapper.selectOne(any())).thenReturn(existing);
        BbpAdminAccessUpdateRequest remove = request("ORG-A", false);
        remove.setRoleCode(role);
        BbpAdminAccessView result = service.update(systemAdmin, "USER-1", remove);
        assertEquals(role, result.getRoleCode());

        verify(directoryService, never()).persons(any(), any());
        verify(grantMapper).updateById(existing);
        verify(auditService).record(systemAdmin, existing, false);
        assertEquals("0", existing.getSdStatus());
        assertFalse(result.isAdminAccessEnabled());
    }

    @Test
    void nonSystemAdminShouldNotDelegatePeerAdministrator() {
        AdminCurrentUser orgAdmin = new AdminCurrentUser();
        orgAdmin.setAuthProvider("BBP");
        orgAdmin.setBbpTenantId("TENANT-A");
        orgAdmin.setBbpOrgId("ORG-A");
        orgAdmin.setRoles(Collections.singletonList("ORG_ADMIN"));

        BusinessException exception = assertThrows(BusinessException.class,
            () -> service.update(orgAdmin, "USER-1", request("ORG-A", true)));

        assertEquals("仅系统管理员可以维护 PCIE 后台访问权限", exception.getMessage());
    }

    @Test
    void loginKeepsBothRestrictedGrantsWithoutGrantingAdmin() {
        when(schemaService.isReady()).thenReturn(true);
        BbpAdminGrant reviewer = grant("G1", "USER-1", "模拟用户", "1");
        reviewer.setRoleCode("EMR_QC_REVIEWER");
        BbpAdminGrant analyst = grant("G2", "USER-1", "模拟用户", "1");
        analyst.setRoleCode("ORG_ANALYST");
        when(grantMapper.selectList(any())).thenReturn(Arrays.asList(reviewer, analyst, reviewer));
        BbpRoleView role = new BbpRoleView();
        role.setTenantId("TENANT-A");
        role.setOrgId("ORG-A");
        role.setUserId("USER-1");
        assertEquals(Arrays.asList("EMR_QC_REVIEWER", "ORG_ANALYST"), service.findActiveRoleCodes(role));
    }

    @Test
    void loginLookupShouldRequireExactTenantOrganizationAndStableUserId() {
        when(schemaService.isReady()).thenReturn(true);
        BbpAdminGrant grant = grant("GRANT-1", "USER-1", "张三", "1");
        when(grantMapper.selectList(any())).thenReturn(Collections.singletonList(grant));
        BbpRoleView role = new BbpRoleView();
        role.setTenantId("TENANT-A");
        role.setOrgId("ORG-A");
        role.setUserId("USER-1");

        assertEquals(Collections.singletonList("ORG_ADMIN"), service.findActiveRoleCodes(role));
    }

    @Test
    void loginLookupShouldReturnEmrQualityControlReviewerRole() {
        when(schemaService.isReady()).thenReturn(true);
        BbpAdminGrant grant = grant("GRANT-QC", "USER-QC", "质控员", "1");
        grant.setRoleCode("EMR_QC_REVIEWER");
        when(grantMapper.selectList(any())).thenReturn(Collections.singletonList(grant));
        BbpRoleView role = new BbpRoleView();
        role.setTenantId("TENANT-A");
        role.setOrgId("ORG-A");
        role.setUserId("USER-QC");

        assertEquals(Collections.singletonList("EMR_QC_REVIEWER"), service.findActiveRoleCodes(role));
    }

    private BbpAdminAccessUpdateRequest request(String orgId, boolean enabled) {
        BbpAdminAccessUpdateRequest request = new BbpAdminAccessUpdateRequest();
        request.setOrgId(orgId);
        request.setEnabled(enabled);
        return request;
    }

    private BbpPersonView person(String userId, String personId, String name, boolean active) {
        BbpPersonView person = new BbpPersonView();
        person.setUserId(userId);
        person.setPersonId(personId);
        person.setName(name);
        person.setCode("D-" + userId);
        person.setOrgId("ORG-A");
        person.setOrgName("第一医院");
        person.setActive(active);
        return person;
    }

    private BbpAdminGrant grant(String id, String userId, String name, String status) {
        BbpAdminGrant grant = new BbpAdminGrant();
        grant.setIdGrant(id);
        grant.setTenantId("TENANT-A");
        grant.setOrgId("ORG-A");
        grant.setBbpUserId(userId);
        grant.setPersonName(name);
        grant.setRoleCode("ORG_ADMIN");
        grant.setSdStatus(status);
        grant.setFgActive("1");
        return grant;
    }
}
