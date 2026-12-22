package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.common.exception.ForbiddenException;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpSessionRegistry;
import com.regionalai.floatingball.server.modules.auth.dto.AdminCurrentUser;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import lombok.Value;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisSessionScope;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.List;

public class QcAccess {
    private final boolean enabled;
    private final BbpSessionRegistry sessions;

    private final boolean simulation;
    private final PhisSessionScope phis;

    QcAccess(boolean simulation, BbpSessionRegistry sessions) {
        this(false, simulation, sessions, null);
    }

    QcAccess(boolean live, boolean simulation, BbpSessionRegistry sessions, PhisSessionScope phis) {
        if (live && simulation) throw new IllegalStateException("住院质控真实模式与模拟模式不能同时开启");
        this.enabled = live || simulation;
        this.simulation = simulation;
        this.sessions = sessions;
        this.phis = phis;
    }

    boolean enabled() {
        return enabled;
    }

    boolean live() {
        return enabled && !simulation;
    }

    @Value
    static class Scope {
        String tenant;
        String org;
        String user;
        String sessionId;
        String role;
        boolean canEdit;

        List<String> owner() {
            return Arrays.asList(tenant, org, user);
        }

        List<String> record(String admission) {
            return Arrays.asList(tenant, org, admission);
        }
    }

    @Value
    static class Session {
        boolean enabled;
        boolean simulation;
        boolean canEdit;
        String orgName;
    }

    Session session() {
        Scope scope = identity();
        return new Session(enabled, simulation, enabled && scope.canEdit, AdminContextHolder.get().getBbpOrgName());
    }

    Scope require() {
        if (!enabled) throw denied();
        return identity();
    }

    Scope editor() {
        Scope scope = require();
        if (!scope.canEdit) throw denied();
        return scope;
    }

    void validate(Scope scope) {
        if (live()) {
            phis.require(scope.sessionId, scope.tenant, scope.org, scope.user, scope.role);
        } else if (!scope.tenant.equals(sessions.requireSession(scope.sessionId).getTenantId())) {
            throw denied();
        }
    }

    private Scope identity() {
        AdminCurrentUser user = AdminContextHolder.get();
        if (user == null || !"BBP".equals(user.getAuthProvider()) || user.getRoles() == null
            || !StringUtils.hasText(user.getBbpTenantId()) || !StringUtils.hasText(user.getBbpOrgId())
            || !StringUtils.hasText(user.getBbpUserId()) || !StringUtils.hasText(user.getAuthSessionId())) {
            throw denied();
        }
        if (live() && !user.getBbpOrgId().equals(user.getIdOrg())) throw denied();
        boolean edit = user.getRoles().contains("SYSTEM_ADMIN");
        if (!edit && !user.getRoles().contains("ORG_ADMIN")) throw denied();
        Scope scope = new Scope(user.getBbpTenantId(), user.getBbpOrgId(), user.getBbpUserId(),
            user.getAuthSessionId(), user.getBbpRoleId(), edit);
        validate(scope);
        return scope;
    }

    private ForbiddenException denied() {
        return new ForbiddenException("IPQC_ACCESS", "住院病历质控未开放或当前身份无权访问");
    }
}
