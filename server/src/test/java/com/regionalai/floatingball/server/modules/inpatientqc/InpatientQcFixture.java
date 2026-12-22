package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.exception.GlobalExceptionHandler;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpCookieJar;
import com.regionalai.floatingball.server.modules.auth.bbp.BbpSessionRegistry;
import com.regionalai.floatingball.server.modules.auth.dto.AdminCurrentUser;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.util.*;

class InpatientQcFixture implements AutoCloseable {
    static final String ROOT = "/admin/api/emr-qc/inpatient";
    final ObjectMapper json = Jackson2ObjectMapperBuilder.json().serializationInclusion(JsonInclude.Include.NON_NULL).build();
    final BbpSessionRegistry sessions = new BbpSessionRegistry();
    final QcAccess access = new QcAccess(true, sessions);
    final QcDatabaseFake database;
    final QcStore store;
    final QcExecutionLogs logs;
    final SimulatedQcSource source = new SimulatedQcSource();
    final QcStandard standard;
    final QcWorkbench bench;
    final QcTasks tasks;
    final AdminCurrentUser user = new AdminCurrentUser();

    InpatientQcFixture() throws IOException {
        this(new QcDatabaseFake());
    }

    InpatientQcFixture(QcDatabaseFake database) throws IOException {
        this.database = database;
        store = database.store(access, json);
        store.recover();
        logs = new QcExecutionLogs(store);
        user.setAuthProvider("BBP");
        user.setAuthSessionId("simulation-session");
        user.setBbpOrgId("SIM-ORG");
        user.setBbpTenantId("SIM-TENANT");
        user.setBbpUserId("SIM-USER");
        user.setBbpOrgName("模拟医院");
        user.setNaUser("模拟管理员");
        user.setRoles(Collections.singletonList("SYSTEM_ADMIN"));
        sessions.register(user.getAuthSessionId(), user.getBbpTenantId(), new BbpCookieJar(),
            System.currentTimeMillis() + 12 * 3600000L);
        standard = new QcStandard(new MemoryStore(), json);
        bench = new QcWorkbench(source, new SimulatedQcReader(), standard, access, store);
        tasks = new QcTasks(source, standard, bench, store);
    }

    MockMvc mvc(Object... extra) {
        return mvcWith(new InpatientQcController(access, standard, bench, tasks, logs), extra);
    }

    MockMvc mvcWith(InpatientQcController controller, Object... extra) {
        List<Object> controllers = new ArrayList<>(Arrays.asList(extra));
        controllers.add(controller);
        return MockMvcBuilders.standaloneSetup(controllers.toArray())
            .setControllerAdvice(new GlobalExceptionHandler())
            .setMessageConverters(new MappingJackson2HttpMessageConverter(json), new ResourceHttpMessageConverter())
            .build();
    }

    @Override
    public void close() {
        tasks.close();
        AdminContextHolder.clear();
    }

    private static class MemoryStore implements QcRevisionStore {
        private final Map<List<String>, List<Revision>> versions = new HashMap<>();

        @Override
        public synchronized List<Revision> history(QcAccess.Scope scope) {
            return new ArrayList<>(versions.getOrDefault(Arrays.asList(scope.getTenant(), scope.getOrg()), Collections.emptyList()));
        }

        @Override
        public synchronized void append(QcAccess.Scope scope, Revision change) {
            List<Revision> list = versions.computeIfAbsent(Arrays.asList(scope.getTenant(), scope.getOrg()), k -> new ArrayList<>());
            if (change.getRevision() != list.size() + 1) throw QcRevisionStore.conflict();
            list.add(0, new Revision(change.getRevision(), change.getItemId(), change.getHow(), change.getSupplement(),
                change.getEditor(), java.time.LocalDateTime.now().withNano(0).toString()));
        }
    }
}
