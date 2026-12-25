package com.regionalai.floatingball.server.modules.emrqc.service;

import com.regionalai.floatingball.server.common.exception.ConflictException;
import com.regionalai.floatingball.server.common.exception.ForbiddenException;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpSessionRegistry;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpStatisticsScope;
import com.regionalai.floatingball.server.modules.auth.dto.AdminCurrentUser;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisSessionScope;
import lombok.Getter;
import lombok.Setter;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** Projects Baiyun's existing authenticated session. No login, grants or role selection here. */
@Component
public class EmrQcAccess {
    private final PhisSessionScope sessions;

    public EmrQcAccess(PhisSessionScope sessions) {
        this.sessions = sessions;
    }

    public static boolean allowed(AdminCurrentUser user) {
        return BbpStatisticsScope.canAccessEmrQc(user);
    }

    Scope require(AdminCurrentUser user) {
        if (!allowed(user) || !StringUtils.hasText(user.getIdOrg()) || !user.getIdOrg().equals(user.getBbpOrgId())) {
            throw new ForbiddenException("AUTH-403", "当前账号无权查询该机构门诊病历");
        }
        BbpSessionRegistry.Session session = sessions.require(user.getAuthSessionId(), user.getBbpTenantId(),
            user.getBbpOrgId(), user.getBbpUserId(), user.getBbpRoleId());
        Scope scope = new Scope();
        scope.setSession(session);
        scope.setAvailable(true);
        scope.setHisOrgId(session.getHisOrgId());
        scope.setHisOrgName(user.getBbpOrgName());
        scope.setDoctorName(user.getNaUser());
        scope.setDeptId(session.getDepartmentId());
        scope.setDeptName(session.getDepartmentName());
        scope.setRoleName(session.getRoleName());
        scope.setSessionExpiresAt(LocalDateTime.ofInstant(Instant.ofEpochMilli(session.getExpiresAt()), ZoneId.systemDefault()));
        return scope;
    }

    Scope describe(AdminCurrentUser user) {
        try {
            return require(user);
        } catch (ConflictException expired) {
            Scope scope = new Scope();
            scope.setUnavailableCode(expired.getCode());
            scope.setUnavailableReason(expired.getMessage());
            return scope;
        }
    }

    @Getter
    @Setter
    static class Scope {
        private BbpSessionRegistry.Session session;
        private boolean available;
        private String hisOrgId, hisOrgName, doctorName, deptId, deptName, roleName;
        private LocalDateTime sessionExpiresAt;
        private String unavailableCode, unavailableReason;
    }
}
