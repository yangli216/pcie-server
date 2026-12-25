package com.regionalai.floatingball.server.modules.auth.bbp;

import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.modules.auth.dto.BbpRoleView;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Component
public class BbpSessionRegistry {

    private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<String, Session>();

    public void register(String sessionId,
                         String tenantId,
                         BbpCookieJar cookies,
                         long expiresAt) {
        register(sessionId, tenantId, cookies, expiresAt, null);
    }

    public void register(String sessionId, String tenantId, BbpCookieJar cookies, long expiresAt, BbpRoleView role) {
        cleanup();
        sessions.put(sessionId, new Session(tenantId, cookies, expiresAt, role));
    }

    public Session requireSession(String sessionId) {
        cleanup();
        if (!StringUtils.hasText(sessionId)) throw new BusinessException("BBP会话已失效，请退出后重新登录");
        Session session = sessions.get(sessionId);
        if (session == null || session.getExpiresAt() < System.currentTimeMillis()) {
            sessions.remove(sessionId);
            throw new BusinessException("BBP会话已失效，请退出后重新登录");
        }
        return session;
    }

    /** A new login, even by the same person, cannot replace this login's directory session. */
    public Session requireSession(String sessionId, String tenantId, String orgId, String userId, String roleId) {
        Session session = requireSession(sessionId);
        // Tenant administrators may have no clinical organization. Only compare the original
        // directory identity here. PHIS always requires all four non-empty identifiers.
        if (!session.sameIdentity(tenantId, orgId, userId, roleId)) {
            throw new BusinessException("BBP目录身份与登录会话不匹配，请重新登录");
        }
        return session;
    }

    public void removeSession(String sessionId) {
        if (sessionId != null) {
            sessions.remove(sessionId);
        }
    }

    private void cleanup() {
        long now = System.currentTimeMillis();
        sessions.entrySet().removeIf(item -> item.getValue().getExpiresAt() < now);
    }

    public static class Session {
        private final String tenantId;
        private final BbpCookieJar cookies;
        private final long expiresAt;

        private final String roleTenant, orgId, userId, roleId, orgCode;
        private final String departmentId, departmentName, roleName;

        Session(String tenantId, BbpCookieJar cookies, long expiresAt) {
            this(tenantId, cookies, expiresAt, null);
        }

        Session(String tenantId, BbpCookieJar cookies, long expiresAt, BbpRoleView role) {
            this.roleTenant = role == null ? null : role.getTenantId();
            this.orgId = role == null ? null : role.getOrgId();
            this.orgCode = role == null ? null : role.getOrgCode();
            this.userId = role == null ? null : role.getUserId();
            this.roleId = role == null ? null : role.getRoleId();
            this.departmentId = role == null ? null : role.getDepartmentId();
            this.departmentName = role == null ? null : role.getDepartmentName();
            this.roleName = role == null ? null : role.getRoleName();
            this.tenantId = tenantId;
            this.cookies = cookies;
            this.expiresAt = expiresAt;
        }

        private boolean sameIdentity(String tenant, String org, String user, String role) {
            return StringUtils.hasText(tenant) && tenant.equals(tenantId) && tenant.equals(roleTenant)
                && Objects.equals(org, orgId) && Objects.equals(user, userId) && Objects.equals(role, roleId);
        }

        public boolean matches(String tenant, String org, String user, String role) {
            return StringUtils.hasText(org) && StringUtils.hasText(user) && StringUtils.hasText(role)
                && sameIdentity(tenant, org, user, role);
        }

        public String getDepartmentId() {
            return departmentId;
        }

        public String getDepartmentName() {
            return departmentName;
        }

        public String getRoleName() {
            return roleName;
        }

        public String getHisOrgId() {
            return StringUtils.hasText(orgCode) ? orgCode.trim() : orgId;
        }

        public String getTenantId() {
            return tenantId;
        }

        public BbpCookieJar getCookies() {
            return cookies;
        }

        public long getExpiresAt() {
            return expiresAt;
        }
    }
}
