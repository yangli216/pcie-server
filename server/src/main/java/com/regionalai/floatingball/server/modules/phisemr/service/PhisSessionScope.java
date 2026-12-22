package com.regionalai.floatingball.server.modules.phisemr.service;

import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ConflictException;
import com.regionalai.floatingball.server.common.exception.ForbiddenException;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpSessionRegistry;
import com.regionalai.floatingball.server.modules.auth.config.AdminAuthMode;
import org.springframework.stereotype.Component;

/** Revalidate the exact login on each read, including worker threads. Never adopt another session. */
@Component
public final class PhisSessionScope {
    private final AdminAuthMode mode;
    private final BbpSessionRegistry sessions;

    public PhisSessionScope(AdminAuthMode mode, BbpSessionRegistry sessions) {
        this.mode = mode;
        this.sessions = sessions;
    }

    public BbpSessionRegistry.Session require(String sessionId, String tenant, String org, String user, String role) {
        mode.requireBbp();
        BbpSessionRegistry.Session session;
        try {
            session = sessions.requireSession(sessionId);
        } catch (BusinessException expired) {
            throw expired();
        }
        if (!session.matches(tenant, org, user, role)) {
            throw new ForbiddenException("AUTH-403", "病历查询身份与登录会话不匹配");
        }
        if (session.getCookies() == null || !session.getCookies().hasNonEmpty("tk")) throw expired();
        return session;
    }

    private ConflictException expired() {
        return new ConflictException("EMR-PHIS-SESSION", "PHIS会话已失效，请重新登录后台");
    }
}
