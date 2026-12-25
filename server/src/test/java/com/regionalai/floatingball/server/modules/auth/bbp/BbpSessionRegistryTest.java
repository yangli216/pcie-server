package com.regionalai.floatingball.server.modules.auth.bbp;

import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.modules.auth.dto.BbpRoleView;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BbpSessionRegistryTest {
    private final BbpSessionRegistry sessions = new BbpSessionRegistry();
    private final long expiry = System.currentTimeMillis() + 60000L;

    private BbpRoleView identity(String org) {
        BbpRoleView role = new BbpRoleView();
        role.setTenantId("T");
        role.setOrgId(org);
        role.setUserId("U");
        role.setRoleId("R");
        return role;
    }

    @Test
    void directoryRequiresOriginalIdentityAndNeverAdoptsANewerLogin() {
        BbpRoleView original = identity("O");
        BbpCookieJar cookies = new BbpCookieJar();
        sessions.register("first", "T", cookies, expiry, original);
        sessions.register("second", "T", new BbpCookieJar(), expiry + 1, original);
        original.setRoleId("changed");
        assertSame(cookies, sessions.requireSession("first", "T", "O", "U", "R").getCookies());
        assertThrows(BusinessException.class, () -> sessions.requireSession("first", "X", "O", "U", "R"));
        assertThrows(BusinessException.class, () -> sessions.requireSession("first", "T", "X", "U", "R"));
        assertThrows(BusinessException.class, () -> sessions.requireSession("first", "T", "O", "X", "R"));
        assertThrows(BusinessException.class, () -> sessions.requireSession("first", "T", "O", "U", "changed"));
        sessions.removeSession("first");
        assertThrows(BusinessException.class, () -> sessions.requireSession("first", "T", "O", "U", "R"));
        assertTrue(sessions.requireSession("second").matches("T", "O", "U", "R"));
    }

    @Test
    void tenantDirectoryCanBeUsedWithoutAClinicalOrganizationButPhisCannot() {
        sessions.register("admin", "T", new BbpCookieJar(), expiry, identity(null));
        BbpSessionRegistry.Session admin = sessions.requireSession("admin", "T", null, "U", "R");
        assertFalse(admin.matches("T", null, "U", "R"));
        assertThrows(BusinessException.class, () -> sessions.requireSession("admin", "T", "O", "U", "R"));
        sessions.register("expired", "T", new BbpCookieJar(), 1L, identity("O"));
        assertThrows(BusinessException.class, () -> sessions.requireSession("expired", "T", "O", "U", "R"));
    }
}
