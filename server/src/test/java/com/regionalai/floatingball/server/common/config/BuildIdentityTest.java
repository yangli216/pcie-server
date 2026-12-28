package com.regionalai.floatingball.server.common.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.modules.config.dto.BootstrapVO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class BuildIdentityTest {
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @Test
    void onlyExposesFullBuildCommitThroughBootstrap() {
        assertNull(BuildIdentity.validCommit("unknown"));
        assertNull(BuildIdentity.validCommit(COMMIT + "+dirty"));
        assertNull(BuildIdentity.validCommit(COMMIT + "\nsecond line"));
        BootstrapVO response = new BootstrapVO();
        ObjectMapper json = new ObjectMapper();
        assertFalse(json.valueToTree(response).has("serverCommit"));
        response.setServerCommit(BuildIdentity.validCommit(COMMIT));
        assertEquals(COMMIT, json.valueToTree(response).get("serverCommit").asText());
    }
}
