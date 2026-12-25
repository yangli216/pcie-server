package com.regionalai.floatingball.server.modules.auth.bbp;

import com.regionalai.floatingball.server.common.exception.ForbiddenException;
import com.regionalai.floatingball.server.modules.auth.dto.AdminCurrentUser;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BbpStatisticsScopeTest {

    private final BbpStatisticsScope scope = new BbpStatisticsScope();

    @Test
    void bbpOrganizationUserShouldResolveOwnOrganization() {
        BbpStatisticsScope.Scope resolved = scope.resolve(user("ORG_ANALYST"), null);

        assertTrue(resolved.isRestricted());
        assertEquals("ORG-A", resolved.getHisOrgId());
        assertEquals("第一医院", resolved.getHisOrgName());
    }

    @Test
    void bbpOrganizationUserShouldRejectOtherOrganization() {
        ForbiddenException exception = assertThrows(ForbiddenException.class,
            () -> scope.resolve(user("ORG_ADMIN"), "ORG-B"));

        assertEquals("AUTH-403", exception.getCode());
    }

    @Test
    void systemAdministratorShouldRemainUnrestricted() {
        BbpStatisticsScope.Scope resolved = scope.resolve(user("SYSTEM_ADMIN"), "ORG-B");

        assertFalse(resolved.isRestricted());
        assertEquals("ORG-B", resolved.getHisOrgId());
    }

    @Test
    void statisticsOnlyShouldExcludeAccountsWithAdministrativeRole() {
        assertTrue(scope.isStatisticsOnly(user("ORG_ANALYST")));

        AdminCurrentUser mixed = user("ORG_ANALYST");
        mixed.setRoles(Arrays.asList("ORG_ANALYST", "ORG_ADMIN"));
        assertFalse(scope.isStatisticsOnly(mixed));
    }

    @Test
    void organizationAnalystShouldReachXiaoshanStatisticsApis() {
        assertTrue(scope.isAllowedStatisticsApi("/admin/api/xiaoshan-analytics/function-modules"));
        assertTrue(scope.isAllowedStatisticsApi("/admin/api/xiaoshan-analytics/function-usage"));
        assertTrue(scope.isAllowedStatisticsApi("/admin/api/xiaoshan-analytics/function-usage/export"));
    }

    @Test
    void emrReviewerShouldOnlyReachEmrQualityControlApis() {
        AdminCurrentUser reviewer = user("EMR_QC_REVIEWER");

        assertTrue(scope.isRestrictedToAssignedFunctions(reviewer));
        for (String resource : Arrays.asList("session", "doctors", "records", "records/id",
                "records/id/analyze", "records/id/review", "tasks", "tasks/latest", "tasks/id")) {
            assertTrue(scope.isAllowedRestrictedApi(reviewer, "/admin/api/emr-qc/" + resource));
        }
        for (String resource : Arrays.asList("inpatient", "inpatient/session", "inpatient/records", "inpatient/tasks",
                "inpatient/standard", "inpatient/execution-logs", "records-extra", "tasks-admin", "unknown")) {
            assertFalse(scope.isAllowedRestrictedApi(reviewer, "/admin/api/emr-qc/" + resource));
        }
        assertTrue(scope.isAllowedRestrictedApi(reviewer, "/admin/api/emr-qc-logs"));
        assertTrue(scope.isAllowedRestrictedApi(reviewer, "/admin/api/emr-qc-logs/options"));
        assertFalse(scope.isAllowedRestrictedApi(reviewer, "/admin/api/emr-qc-logs-evil"));
        assertTrue(scope.isAllowedRestrictedApi(reviewer, "/admin/api/auth/me"));
        assertFalse(scope.isAllowedRestrictedApi(reviewer, "/admin/api/users"));
        assertFalse(scope.isAllowedRestrictedApi(reviewer, "/admin/api/analytics/summary"));
    }

    @Test
    void analystAndEmrReviewerShouldReceiveUnionWithoutAdministrativeApis() {
        AdminCurrentUser mixed = user("ORG_ANALYST");
        mixed.setRoles(Arrays.asList("ORG_ANALYST", "EMR_QC_REVIEWER"));

        assertTrue(scope.isRestrictedToAssignedFunctions(mixed));
        assertTrue(scope.isAllowedRestrictedApi(mixed, "/admin/api/analytics/summary"));
        assertTrue(scope.isAllowedRestrictedApi(mixed, "/admin/api/emr-qc/session"));
        assertFalse(scope.isAllowedRestrictedApi(mixed, "/admin/api/configs"));
        assertTrue(BbpStatisticsScope.canAccessEmrQc(mixed));
    }

    @Test
    void emrQualityControlAccessRequiresBbpAndAnAuthorizedRole() {
        assertTrue(BbpStatisticsScope.canAccessEmrQc(user("SYSTEM_ADMIN")));
        assertTrue(BbpStatisticsScope.canAccessEmrQc(user("ORG_ADMIN")));
        assertTrue(BbpStatisticsScope.canAccessEmrQc(user("EMR_QC_REVIEWER")));
        assertFalse(BbpStatisticsScope.canAccessEmrQc(user("ORG_ANALYST")));

        AdminCurrentUser local = user("EMR_QC_REVIEWER");
        local.setAuthProvider("LOCAL");
        assertFalse(BbpStatisticsScope.canAccessEmrQc(local));
    }

    @Test
    void inpatientGrantsOpenOnlyTheirOwnResourcesAndCombineWithOtherGrants() {
        AdminCurrentUser reviewer = user("INPATIENT_QC_REVIEWER");
        String root = "/admin/api/emr-qc/inpatient/";
        assertTrue(scope.isRestrictedToAssignedFunctions(reviewer));
        assertTrue(BbpStatisticsScope.canAccessInpatientQc(reviewer));
        assertFalse(BbpStatisticsScope.canAccessEmrQc(reviewer));
        for (String path : Arrays.asList("session", "records", "records/id", "records/id/documents/doc",
            "records/id/analyze", "records/id/issues/issue/confirm", "tasks", "tasks/latest", "execution-logs",
            "execution-logs/id", "standard", "standard/history", "standard/preview", "standard/image")) {
            assertTrue(scope.isAllowedRestrictedApi(reviewer, root + path), path);
        }
        for (String path : Arrays.asList("emr-qc/session", "emr-qc/records", "emr-qc-logs", "emr-qc/inpatient-admin",
            "emr-qc/inpatient/records-export", "emr-qc/inpatient/standard/delete", "emr-qc/inpatient/settings",
            "users", "ai-user-permissions", "analytics/summary", "bbp/admin-access")) {
            assertFalse(scope.isAllowedRestrictedApi(reviewer, "/admin/api/" + path), path);
        }
        reviewer.setRoles(Arrays.asList("INPATIENT_QC_REVIEWER", "ORG_ANALYST"));
        assertFalse(scope.isStatisticsOnly(reviewer));
        assertTrue(scope.isAllowedRestrictedApi(reviewer, "/admin/api/analytics/summary"));
        assertFalse(scope.isAllowedRestrictedApi(reviewer, "/admin/api/emr-qc/records"));
        reviewer.setRoles(Arrays.asList("INPATIENT_QC_REVIEWER", "EMR_QC_REVIEWER", "ORG_ANALYST"));
        assertTrue(scope.isRestrictedToAssignedFunctions(reviewer));
        assertTrue(scope.isAllowedRestrictedApi(reviewer, root + "records"));
        assertTrue(scope.isAllowedRestrictedApi(reviewer, "/admin/api/emr-qc/records"));
        assertFalse(scope.isAllowedRestrictedApi(reviewer, "/admin/api/users"));
        reviewer.setAuthProvider("LOCAL");
        assertFalse(BbpStatisticsScope.canAccessInpatientQc(reviewer));
    }

    private AdminCurrentUser user(String role) {
        AdminCurrentUser user = new AdminCurrentUser();
        user.setAuthProvider("BBP");
        user.setBbpOrgId("ORG-A");
        user.setBbpOrgName("第一医院");
        user.setRoles(Collections.singletonList(role));
        return user;
    }
}
