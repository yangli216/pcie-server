package com.regionalai.floatingball.server.modules.emrqc.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.common.exception.ConflictException;
import com.regionalai.floatingball.server.common.exception.NotFoundException;
import com.regionalai.floatingball.server.common.exception.ServiceUnavailableException;
import com.regionalai.floatingball.server.modules.auth.dto.AdminCurrentUser;
import com.regionalai.floatingball.server.modules.emrqc.config.EmrQcProperties;
import com.regionalai.floatingball.server.modules.emrqc.dto.EmrQcAnalysisVO;
import com.regionalai.floatingball.server.modules.emrqc.dto.EmrQcTaskCreateRequest;
import com.regionalai.floatingball.server.modules.emrqc.entity.AiEmrQcTask;
import com.regionalai.floatingball.server.modules.emrqc.mapper.AiEmrQcTaskMapper;
import com.regionalai.floatingball.server.modules.phisemr.model.PhisEmrRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EmrQcTaskServiceTest {

    @Mock
    private EmrQcSchemaService schemaService;
    @Mock
    private EmrQcService emrQcService;
    @Mock
    private EmrQcAuditService auditService;
    @Mock
    private AiEmrQcTaskMapper taskMapper;

    private EmrQcTaskService service;

    @BeforeEach
    void setUp() {
        EmrQcProperties properties = new EmrQcProperties();
        properties.setEnabled(true);
        properties.setMaxTaskRecords(50);
        service = new EmrQcTaskService(properties, schemaService, emrQcService, auditService,
            taskMapper, new ObjectMapper(), new SensitiveDataMasker());
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    @Test
    void createRejectsMoreThanFiftyRecordsWithoutInserting() {
        AdminCurrentUser user = user();
        when(emrQcService.context(user, "req")).thenReturn(context(user));

        EmrQcTaskCreateRequest request = new EmrQcTaskCreateRequest();
        request.setRecordIds(ids(51));

        BusinessException exception = assertThrows(BusinessException.class,
            () -> service.create(user, request, "req"));

        assertEquals("EMR-QC-400", exception.getCode());
        verify(taskMapper, never()).insert(any());
    }

    @Test
    void createRejectsWholeBatchWhenAnyRecordIsOutsideSessionScope() {
        AdminCurrentUser user = user();
        when(emrQcService.context(user, "req")).thenReturn(context(user));
        when(emrQcService.requireRecord(any(), eq("A"))).thenReturn(record("A"));
        when(emrQcService.requireRecord(any(), eq("B")))
            .thenThrow(new NotFoundException("EMR-RECORD-NOT-FOUND", "病历不存在或不在当前查询范围内"));

        EmrQcTaskCreateRequest request = new EmrQcTaskCreateRequest();
        request.setRecordIds(Arrays.asList("A", "B"));

        NotFoundException exception = assertThrows(NotFoundException.class,
            () -> service.create(user, request, "req"));

        assertEquals("EMR-RECORD-NOT-FOUND", exception.getCode());
        verify(taskMapper, never()).insert(any());
    }

    @Test
    void createRejectsConcurrentTaskForSameOperator() {
        AdminCurrentUser user = user();
        when(emrQcService.context(user, "req")).thenReturn(context(user));
        when(emrQcService.requireRecord(any(), eq("A"))).thenReturn(record("A"));
        when(taskMapper.selectCount(any())).thenReturn(1L);

        EmrQcTaskCreateRequest request = new EmrQcTaskCreateRequest();
        request.setRecordIds(new ArrayList<String>(Arrays.asList("A")));

        ConflictException exception = assertThrows(ConflictException.class,
            () -> service.create(user, request, "req"));

        assertEquals("EMR-QC-TASK-BUSY", exception.getCode());
        verify(taskMapper, never()).insert(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ai", "proxy_refill"})
    void batchProgressAccumulatesPerRecordFailuresWithoutAbortingBatch(String source) throws Exception {
        AdminCurrentUser user = user();
        when(emrQcService.context(user, "req")).thenReturn(context(user));
        when(emrQcService.requireRecord(any(), eq("A"))).thenReturn(record("A"));
        when(emrQcService.requireRecord(any(), eq("B"))).thenReturn(record("B"));
        when(taskMapper.selectCount(any())).thenReturn(0L);

        final AtomicReference<AiEmrQcTask> saved = new AtomicReference<AiEmrQcTask>();
        doAnswer(invocation -> {
            AiEmrQcTask task = invocation.getArgument(0);
            task.setIdTask("TASK1");
            saved.set(task);
            return 1;
        }).when(taskMapper).insert(any());
        when(taskMapper.selectById("TASK1")).thenAnswer(invocation -> saved.get());

        final CountDownLatch finished = new CountDownLatch(1);
        doAnswer(invocation -> {
            AiEmrQcTask task = invocation.getArgument(0);
            if ("completed".equals(task.getStatus())
                || "partially_completed".equals(task.getStatus())
                || "failed".equals(task.getStatus())) {
                finished.countDown();
            }
            return 1;
        }).when(taskMapper).updateById(any());

        EmrQcAnalysisVO success = new EmrQcAnalysisVO();
        success.setScore("proxy_refill".equals(source) ? 100 : 82);
        success.setFindingCount("proxy_refill".equals(source) ? 0 : 5);
        success.setHighSeverityCount("proxy_refill".equals(source) ? 0 : 1);
        success.setAnalysisId("ANALYSIS-CURRENT");
        success.setResultSource(source);
        when(emrQcService.analyzeForTask(any(), org.mockito.ArgumentMatchers.argThat(r -> r != null && "A".equals(r.getIdMedrecdoc())), eq(false))).thenReturn(success);
        when(emrQcService.analyzeForTask(any(), org.mockito.ArgumentMatchers.argThat(r -> r != null && "B".equals(r.getIdMedrecdoc())), eq(false)))
            .thenThrow(new ServiceUnavailableException("EMR-PHIS-UNAVAILABLE", "upstream: synthetic-private-payload"));

        EmrQcTaskCreateRequest request = new EmrQcTaskCreateRequest();
        request.setRecordIds(Arrays.asList("A", "B"));

        assertEquals("queued", service.create(user, request, "req").getStatus());
        assertTrue(finished.await(5, TimeUnit.SECONDS), "batch task should finish");

        AiEmrQcTask task = saved.get();
        assertEquals("partially_completed", task.getStatus());
        assertEquals(2, task.getProcessedCount());
        assertEquals(1, task.getSucceededCount());
        assertEquals(1, task.getFailedCount());
        assertTrue(task.getFinishedAt() != null);
        verify(emrQcService, org.mockito.Mockito.times(1)).requireRecord(any(), eq("A"));
        verify(emrQcService, org.mockito.Mockito.times(1)).requireRecord(any(), eq("B"));
        com.fasterxml.jackson.databind.JsonNode items = new ObjectMapper().readTree(saved.get().getItemsJson());
        assertEquals("proxy_refill".equals(source) ? 0 : 1, items.get(0).path("highSeverityCount").asInt());
        assertEquals("ANALYSIS-CURRENT", items.get(0).path("analysisId").asText());
        assertEquals(source, items.get(0).path("resultSource").asText());
        assertEquals("proxy_refill".equals(source), items.get(0).path("proxyRefill").asBoolean());
        com.regionalai.floatingball.server.modules.emrqc.dto.EmrQcTaskVO.Item[] restored = new ObjectMapper().readValue(
            saved.get().getItemsJson(), com.regionalai.floatingball.server.modules.emrqc.dto.EmrQcTaskVO.Item[].class);
        assertEquals("proxy_refill".equals(source), restored[0].isProxyRefill());
        assertEquals(false, restored[1].isProxyRefill());
        assertEquals("EMR-PHIS-UNAVAILABLE", restored[1].getErrorCode());
        assertEquals("无法读取或核对 PHIS 病历，请重新查询", restored[1].getErrorMessage());
        assertEquals(false, saved.get().getItemsJson().contains("synthetic-private-payload"));
        verify(auditService).record(any(), eq("batch_analyze"), isNull(), anyString(), eq("queued"));
    }

    @Test
    void runsFiveRecordsConcurrentlyAndPersistsEveryCompletion() throws Exception {
        AdminCurrentUser user = user();
        when(emrQcService.context(user, "req")).thenReturn(context(user));
        when(emrQcService.requireRecord(any(), anyString())).thenAnswer(invocation -> record(invocation.getArgument(1)));
        when(taskMapper.selectCount(any())).thenReturn(0L);
        AtomicReference<AiEmrQcTask> saved = new AtomicReference<AiEmrQcTask>();
        doAnswer(invocation -> {
            AiEmrQcTask task = invocation.getArgument(0);
            task.setIdTask("TASK1");
            saved.set(task);
            return 1;
        }).when(taskMapper).insert(any());
        when(taskMapper.selectById("TASK1")).thenAnswer(invocation -> saved.get());
        CountDownLatch started = new CountDownLatch(5);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        doAnswer(invocation -> {
            AiEmrQcTask task = invocation.getArgument(0);
            if ("completed".equals(task.getStatus())) finished.countDown();
            return 1;
        }).when(taskMapper).updateById(any());
        when(emrQcService.analyzeForTask(any(), any(), eq(false))).thenAnswer(invocation -> {
            int current = active.incrementAndGet();
            maximum.accumulateAndGet(current, Math::max);
            started.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("timeout");
                EmrQcAnalysisVO analysis = new EmrQcAnalysisVO();
                analysis.setScore(90);
                analysis.setFindingCount(1);
                return analysis;
            } finally {
                active.decrementAndGet();
            }
        });
        EmrQcTaskCreateRequest request = new EmrQcTaskCreateRequest();
        request.setRecordIds(ids(7));
        service.create(user, request, "req");
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS), "five analyses should start before any completes");
            assertEquals(5, active.get());
        } finally {
            release.countDown();
        }
        assertTrue(finished.await(5, TimeUnit.SECONDS));
        assertEquals(5, maximum.get());
        assertEquals(7, saved.get().getProcessedCount());
        assertEquals(7, saved.get().getSucceededCount());
        assertEquals(0, saved.get().getFailedCount());
        assertEquals(7, new ObjectMapper().readTree(saved.get().getItemsJson()).findValuesAsText("status").stream().filter("succeeded"::equals).count());
    }

    @Test
    void concurrencyConfigurationIsBounded() {
        EmrQcProperties properties = new EmrQcProperties();
        assertEquals(5, properties.getWorkerConcurrency());
        properties.setWorkerConcurrency(100);
        assertEquals(5, properties.getWorkerConcurrency());
        properties.setWorkerConcurrency(0);
        assertEquals(1, properties.getWorkerConcurrency());
    }

    @Test
    void taskLookupOnlyReturnsTasksOwnedByCurrentOperator() {
        AdminCurrentUser user = user();
        when(emrQcService.context(user, "req")).thenReturn(context(user));
        when(taskMapper.selectOne(any())).thenReturn(null);

        NotFoundException exception = assertThrows(NotFoundException.class,
            () -> service.get(user, "TASK-OTHER", "req"));

        assertEquals("EMR-RECORD-NOT-FOUND", exception.getCode());
    }

    private AdminCurrentUser user() {
        AdminCurrentUser user = new AdminCurrentUser();
        user.setAuthProvider("BBP");
        user.setAuthSessionId("s1");
        user.setBbpTenantId("tenant");
        user.setIdOrg("ORG001");
        user.setBbpUserId("BBP-USER-1");
        user.setNaUser("张三");
        return user;
    }

    private EmrQcContext context(AdminCurrentUser user) {
        return new EmrQcContext(user, null, "ORG001", "req");
    }

    private PhisEmrRecord record(String id) {
        PhisEmrRecord record = new PhisEmrRecord();
        record.setIdMedrecdoc(id);
        record.setPatientName("张三");
        return record;
    }

    private List<String> ids(int count) {
        List<String> ids = new ArrayList<String>();
        for (int index = 0; index < count; index++) {
            ids.add("R" + index);
        }
        return ids;
    }
}
