package com.regionalai.floatingball.server.modules.emrtemplate.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientFieldPolicy;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientPolicyReceipt;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientPolicyResolution;
import com.regionalai.floatingball.server.common.exception.ConflictException;
import com.regionalai.floatingball.server.common.exception.ForbiddenException;
import com.regionalai.floatingball.server.security.AdminContextHolder;
import com.regionalai.floatingball.server.modules.auth.dto.AdminCurrentUser;
import com.regionalai.floatingball.server.modules.audit.service.AuditService;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import java.util.Objects;
import java.util.stream.Collectors;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.api.PageRequest;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.modules.device.entity.AiDevice;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateDictionaryItemSnapshot;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateFieldSnapshot;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateMappingOverrideVO;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateMappingRequest;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateParseSnapshot;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateSnapshotReceipt;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateSnapshotRequest;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateSnapshotResolution;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateSnapshotResolveRequest;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateSnapshotVO;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.StrictOutpatientEmrSnapshotDto;
import com.regionalai.floatingball.server.modules.emrtemplate.dto.OutpatientEmrTemplateDecodedResponse;
import com.regionalai.floatingball.server.modules.emrtemplate.entity.AiOutpatientEmrTemplateMapping;
import com.regionalai.floatingball.server.modules.emrtemplate.entity.AiOutpatientEmrTemplateSnapshot;
import com.regionalai.floatingball.server.modules.emrtemplate.mapper.AiOutpatientEmrTemplateMappingMapper;
import com.regionalai.floatingball.server.modules.emrtemplate.mapper.AiOutpatientEmrTemplateSnapshotMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class OutpatientEmrTemplateSnapshotService {

    private static final Logger log = LoggerFactory.getLogger(OutpatientEmrTemplateSnapshotService.class);

    private static final String ACTIVE = "1";
    private static final String DELETED_TEMPLATE_HTML = "<!-- deleted -->";
    private static final String EMPTY_PARSE = "{\"schemaVersion\":\"outpatient-emr-template-pair.v1\",\"fields\":[]}";
    private static final String RESOLVE_SCHEMA = "outpatient-emr-template-pair-resolve.v1";
    private static final String RESOLUTION_SCHEMA = "outpatient-emr-template-pair-resolution.v1";
    private static final String SNAPSHOT_SCHEMA = "outpatient-emr-template-pair-snapshot.v1";
    private static final String PARSE_SCHEMA = "outpatient-emr-template-pair.v1";
    private static final String MAPPING_STATUS_MAPPED = "mapped";
    private static final String MAPPING_STATUS_UNMAPPED = "unmapped";
    private static final int MAX_TEMPLATE_SOURCE_BYTES = 1024 * 1024;
    private static final int MAX_PARSE_RESULT_BYTES = 2 * 1024 * 1024;
    private static final int MAX_FIELD_COUNT = 2000;
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[a-f0-9]{64}$");

    private static final Set<String> RECORD_FIELDS = unmodifiableSet(
        "chiefComplaint",
        "historyOfPresentIllness",
        "pastMedicalHistory",
        "personalHistory",
        "menstrualHistory",
        "maritalReproductiveHistory",
        "familyHistory",
        "physicalExam",
        "precautions"
    );
    private static final String MANUAL_OVERRIDE_SOURCE = "manual-override";
    /** Sources a client-side automatic parse may register; manual-override is an overlay only. */
    private static final Set<String> MAPPING_SOURCES = unmodifiableSet(
        "definition-record-field",
        "definition-article-record-field",
        "canonical-id",
        "deterministic-alias",
        "deterministic-article",
        "unmapped"
    );
    private static final Set<String> PROJECTION_MODES = unmodifiableSet("direct", "section-compose");

    private final AiOutpatientEmrTemplateSnapshotMapper snapshotMapper;
    private final AiOutpatientEmrTemplateMappingMapper mappingMapper;
    private final ObjectMapper objectMapper;
    private final OutpatientEmrTemplateDecodeService decodeService;
    private final AuditService auditService;
    private final TransactionTemplate transactions;
    private final OutpatientTemplateInitialAnalysis initialAnalysis;

    public OutpatientEmrTemplateSnapshotService(AiOutpatientEmrTemplateSnapshotMapper snapshotMapper,
                                                 AiOutpatientEmrTemplateMappingMapper mappingMapper,
                                                 ObjectMapper objectMapper,
                                                 OutpatientEmrTemplateDecodeService decodeService,
                                                 AuditService auditService,
                                                 PlatformTransactionManager transactionManager,
                                                 OutpatientTemplateInitialAnalysis initialAnalysis) {
        this.snapshotMapper = snapshotMapper;
        this.mappingMapper = mappingMapper;
        this.objectMapper = objectMapper;
        this.decodeService = decodeService;
        this.auditService = auditService;
        this.initialAnalysis = initialAnalysis;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotResolution resolve(
        AiDevice device,
        OutpatientEmrTemplateSnapshotResolveRequest request
    ) {
        ValidatedResolve validated = validateResolve(device, request);
        boolean v2 = "outpatient-emr-template-pair-resolve.v2".equals(request.getSchemaVersion());
        AiOutpatientEmrTemplateSnapshot entity = registeredSnapshot(validated.idOrg, validated.templateId);
        if (entity == null) return missingResolution(validated, v2);
        requireDeviceCompatibility(entity, validated.templateHash, v2 && Boolean.TRUE.equals(request.getSupportsTemplateIdReuse()));
        String id = entity.getIdSnapshot();
        String storedTemplateId = entity.getTemplateId();
        String storedTemplateHash = entity.getTemplateHash();
        if (!v2) requireLegacyCompatible(entity);
        boolean includeImported = !storedTemplateHash.equals(validated.templateHash);
        requireVisibilityCompatible(entity, request.getSupportsFieldVisibility(), includeImported);
        OutpatientEmrTemplateParseSnapshot parseResult = readHistoricalFields(entity, includeImported);
        Long receivedAt = toEpochMillis(entity.getLastReceivedAt());
        if (receivedAt == null) {
            throw new BusinessException("历史模板解析接收时间缺失");
        }
        log.info(
            "outpatient emr template snapshot resolved. idSnapshot={}, templateId={}, templateHash={}, hit=true",
            id,
            storedTemplateId,
            storedTemplateHash
        );
        OutpatientEmrTemplateSnapshotResolution result = new OutpatientEmrTemplateSnapshotResolution(
            RESOLUTION_SCHEMA,
            Boolean.TRUE,
            id,
            storedTemplateId,
            storedTemplateHash,
            parseResult,
            receivedAt
        );
        return v2 ? new OutpatientPolicyResolution(result, fieldPolicy(entity, parseResult)) : result;
    }

    private OutpatientEmrTemplateSnapshotResolution missingResolution(ValidatedResolve validated, boolean v2) {
        log.info("outpatient emr template snapshot resolved. templateId={}, templateHash={}, hit=false",
            validated.templateId, validated.templateHash);
        OutpatientEmrTemplateSnapshotResolution miss = new OutpatientEmrTemplateSnapshotResolution(
            RESOLUTION_SCHEMA, Boolean.FALSE, null, validated.templateId, validated.templateHash, null, null);
        return v2 ? new OutpatientPolicyResolution(miss, null) : miss;
    }

    public OutpatientEmrTemplateSnapshotReceipt save(AiDevice device,
                                                      OutpatientEmrTemplateSnapshotRequest request) {
        OutpatientEmrTemplateSnapshotRequest decoded = decodeSnapshotSources(request);
        ValidatedSnapshot validated = validate(device, decoded);
        OutpatientEmrTemplateSnapshotReceipt receipt;
        try {
            receipt = transactions.execute(status -> register(device, decoded, validated, true));
        } catch (DuplicateKeyException conflict) {
            // PostgreSQL aborts the failed insert transaction. Read a concurrent winner after rollback.
            OutpatientEmrTemplateSnapshotReceipt winner = transactions.execute(status -> register(device, decoded, validated, false));
            if (winner == null) throw conflict;
            return winner;
        }
        if (Boolean.TRUE.equals(receipt.getDeduplicated())) return receipt;

        // Only the committed insertion grants this call a one-time analysis attempt.
        Map<String, String> suggestions;
        try {
            suggestions = initialAnalysis.analyze(device, decoded.getTemplateName(), decoded.getParseResult().getFields());
        } catch (RuntimeException failure) {
            log.warn("outpatient template initial analysis unavailable. idSnapshot={}, reason={}",
                receipt.getId(), failure.getClass().getSimpleName());
            suggestions = Collections.emptyMap();
        }
        final Map<String, String> meanings = suggestions;
        return transactions.execute(status -> finishFirstRegistration(decoded, validated.idOrg, receipt, meanings));
    }

    private OutpatientEmrTemplateSnapshotReceipt finishFirstRegistration(OutpatientEmrTemplateSnapshotRequest request,
            String org, OutpatientEmrTemplateSnapshotReceipt created, Map<String, String> meanings) {
        snapshotMapper.lockVersion(created.getId());
        AiOutpatientEmrTemplateSnapshot row = snapshotMapper.selectById(created.getId());
        if (row == null || !org.equals(row.getIdOrg()) || !request.getTemplateId().equals(row.getTemplateId())
            || !request.getTemplateHash().equals(row.getTemplateHash())) throw revisionConflict();
        requireDeviceCompatibility(row, request.getTemplateHash(), true);
        // An administrator may have edited or disabled the template while the model was running.
        if (revision(row) == 0 && "enabled".equals(state(row)) && meanings != null && !meanings.isEmpty()) {
            Map<String, OutpatientFieldPolicy.Settings> rules = settings(row);
            boolean changed = false;
            for (OutpatientEmrTemplateFieldSnapshot field : request.getParseResult().getFields()) {
                String suggestion = meanings.get(field.getId());
                if (!StringUtils.hasText(suggestion) || suggestion.length() > 2000) continue;
                rules.computeIfAbsent(field.getId(), id -> new OutpatientFieldPolicy.Settings()).setInitialMeaning(suggestion.trim());
                changed = true;
            }
            if (changed) {
                writeFieldSettings(row, rules);
                row.setPolicyRevision(1L);
                snapshotMapper.update(null, new UpdateWrapper<AiOutpatientEmrTemplateSnapshot>()
                    .eq("id_snapshot", row.getIdSnapshot()).set("field_rules_json", row.getFieldRulesJson())
                    .set("policy_revision", row.getPolicyRevision()).set("update_time", LocalDateTime.now()));
            }
        }
        return versionReceipt(request, row, created);
    }

    private OutpatientEmrTemplateSnapshotReceipt register(AiDevice device, OutpatientEmrTemplateSnapshotRequest request,
                                                           ValidatedSnapshot validated, boolean allowInsert) {
        if (!validated.idOrg.equals(snapshotMapper.lockRegistrationOrg(validated.idOrg))) {
            throw new BusinessException("模板登记机构不存在");
        }
        AiOutpatientEmrTemplateSnapshot existing = registeredSnapshot(validated.idOrg, validated.templateId);
        if (existing != null) {
            requireDeviceCompatibility(existing, validated.templateHash, "outpatient-emr-template-pair-snapshot.v2".equals(request.getSchemaVersion())
                && Boolean.TRUE.equals(request.getSupportsTemplateIdReuse()));
            return versionReceipt(request, existing, existingReceipt(existing));
        }
        if (!allowInsert) return null;
        LocalDateTime receivedAt = LocalDateTime.now();
        AiOutpatientEmrTemplateSnapshot entity = new AiOutpatientEmrTemplateSnapshot();
        entity.setIdSnapshot(UUID.randomUUID().toString().replace("-", ""));
        entity.setIdOrg(validated.idOrg);
        entity.setTemplateHash(validated.templateHash);
        entity.setFgActive(ACTIVE);
        applySnapshot(entity, device, request, validated, receivedAt);
        entity.setTemplateState("enabled");
        entity.setPolicyRevision(0L);
        setCounts(entity, describeFields(entity, request.getParseResult()));
        snapshotMapper.insert(entity);

        log.info(
            "outpatient emr template snapshot received. idSnapshot={}, templateHash={}, deduplicated={}",
            entity.getIdSnapshot(),
            validated.templateHash,
            false
        );
        return versionReceipt(request, entity, new OutpatientEmrTemplateSnapshotReceipt(
            entity.getIdSnapshot(),
            validated.templateHash,
            Boolean.FALSE,
            toEpochMillis(receivedAt)
        ));
    }

    private void requireDeviceCompatibility(AiOutpatientEmrTemplateSnapshot row, String incomingHash, boolean supportsReuse) {
        if ("deleted".equals(state(row))) {
            throw new ConflictException("OUTPATIENT_TEMPLATE_DELETED", "此模板已由管理员删除");
        }
        if (!incomingHash.equals(row.getTemplateHash()) && !supportsReuse) {
            throw new ConflictException("OUTPATIENT_TEMPLATE_ID_REUSE_CLIENT_UPGRADE_REQUIRED", "此模板已按 ID 登记，请升级客户端后重试");
        }
    }

    private OutpatientEmrTemplateSnapshotRequest decodeSnapshotSources(OutpatientEmrTemplateSnapshotRequest request) {
        if (request == null || (!OutpatientEmrTemplateDecodeService.hasDataUriSource(request.getTemplateHtml())
            && !OutpatientEmrTemplateDecodeService.hasDataUriSource(request.getTemplateDefinition()))) {
            return request;
        }
        OutpatientEmrTemplateDecodedResponse decoded = decodeService.decodePair(
            request.getTemplateHtml(), request.getTemplateDefinition()
        );
        OutpatientEmrTemplateSnapshotRequest normalized = new OutpatientEmrTemplateSnapshotRequest();
        normalized.setSchemaVersion(request.getSchemaVersion());
        normalized.setSupportsFieldVisibility(request.getSupportsFieldVisibility());
        normalized.setSupportsTemplateIdReuse(request.getSupportsTemplateIdReuse());
        normalized.setTemplateId(request.getTemplateId());
        normalized.setTemplateName(request.getTemplateName());
        normalized.setTemplateHash(request.getTemplateHash());
        normalized.setTemplateHtml(decoded.getTemplateHtml());
        normalized.setTemplateDefinition(decoded.getTemplateDefinition());
        normalized.setParseResult(request.getParseResult());
        normalized.getUnknownFields().putAll(request.getUnknownFields());
        return normalized;
    }

    private OutpatientEmrTemplateSnapshotReceipt existingReceipt(
        AiOutpatientEmrTemplateSnapshot entity
    ) {
        String id = requireText(entity.getIdSnapshot(), "历史解析.id", 32);
        String storedTemplateId = requireText(entity.getTemplateId(), "历史解析.templateId", 128);
        String storedTemplateHash = requireSha256(entity.getTemplateHash(), "历史解析.templateHash");
        Long receivedAt = toEpochMillis(entity.getLastReceivedAt());
        if (receivedAt == null) {
            throw new BusinessException("历史模板解析接收时间缺失");
        }
        log.info(
            "outpatient emr template snapshot registration deduplicated without write. "
                + "idSnapshot={}, templateId={}, templateHash={}",
            id,
            storedTemplateId,
            storedTemplateHash
        );
        return new OutpatientEmrTemplateSnapshotReceipt(
            id,
            storedTemplateHash,
            Boolean.TRUE,
            receivedAt
        );
    }

    public PageResponse<OutpatientEmrTemplateSnapshotVO> list(long current,
                                                               long size,
                                                               String keyword) {
        return list(current, size, keyword, null);
    }

    public PageResponse<OutpatientEmrTemplateSnapshotVO> list(long current, long size, String keyword, String state) {
        PageRequest pageRequest = PageRequest.of(current, size);
        Page<AiOutpatientEmrTemplateSnapshot> page = new Page<AiOutpatientEmrTemplateSnapshot>(
            pageRequest.getCurrent(),
            pageRequest.getSize()
        );
        LambdaQueryWrapper<AiOutpatientEmrTemplateSnapshot> wrapper =
            new LambdaQueryWrapper<AiOutpatientEmrTemplateSnapshot>()
                .select(
                    AiOutpatientEmrTemplateSnapshot::getIdSnapshot,
                    AiOutpatientEmrTemplateSnapshot::getIdOrg,
                    AiOutpatientEmrTemplateSnapshot::getIdRegion,
                    AiOutpatientEmrTemplateSnapshot::getIdDevice,
                    AiOutpatientEmrTemplateSnapshot::getCdDevice,
                    AiOutpatientEmrTemplateSnapshot::getTemplateId,
                    AiOutpatientEmrTemplateSnapshot::getTemplateName,
                    AiOutpatientEmrTemplateSnapshot::getTemplateHash,
                    AiOutpatientEmrTemplateSnapshot::getTemplateState,
                    AiOutpatientEmrTemplateSnapshot::getPolicyRevision,
                    AiOutpatientEmrTemplateSnapshot::getAiFieldCount,
                    AiOutpatientEmrTemplateSnapshot::getCustomPromptCount,
                    AiOutpatientEmrTemplateSnapshot::getFieldCount,
                    AiOutpatientEmrTemplateSnapshot::getWritableFieldCount,
                    AiOutpatientEmrTemplateSnapshot::getDictionaryFieldCount,
                    AiOutpatientEmrTemplateSnapshot::getMappedFieldCount,
                    AiOutpatientEmrTemplateSnapshot::getLastReceivedAt,
                    AiOutpatientEmrTemplateSnapshot::getFgActive,
                    AiOutpatientEmrTemplateSnapshot::getInsertTime,
                    AiOutpatientEmrTemplateSnapshot::getUpdateTime
                )
                .eq(AiOutpatientEmrTemplateSnapshot::getFgActive, ACTIVE)
                .orderByDesc(AiOutpatientEmrTemplateSnapshot::getLastReceivedAt);

        if (state != null && !Arrays.asList("enabled", "disabled", "deleted").contains(state))
            throw new BusinessException("模板状态不支持");
        if (state == null) wrapper.ne(AiOutpatientEmrTemplateSnapshot::getTemplateState, "deleted");
        else wrapper.eq(AiOutpatientEmrTemplateSnapshot::getTemplateState, state);
        String org = adminOrgScope();
        if (org != null) wrapper.eq(AiOutpatientEmrTemplateSnapshot::getIdOrg, org);
        if (StringUtils.hasText(keyword)) {
            String normalizedKeyword = keyword.trim();
            wrapper.and(q -> q.like(AiOutpatientEmrTemplateSnapshot::getTemplateId, normalizedKeyword)
                .or()
                .like(AiOutpatientEmrTemplateSnapshot::getTemplateName, normalizedKeyword)
                .or()
                .like(AiOutpatientEmrTemplateSnapshot::getTemplateHash, normalizedKeyword));
        }
        Page<AiOutpatientEmrTemplateSnapshot> result = snapshotMapper.selectPage(page, wrapper);
        List<String> legacyIds = result.getRecords().stream()
            .filter(row -> row.getAiFieldCount() == null || row.getCustomPromptCount() == null)
            .map(AiOutpatientEmrTemplateSnapshot::getIdSnapshot).collect(Collectors.toList());
        Map<String, AiOutpatientEmrTemplateSnapshot> legacy = new LinkedHashMap<>();
        if (!legacyIds.isEmpty()) {
            for (AiOutpatientEmrTemplateSnapshot row : snapshotMapper.selectList(
                    new LambdaQueryWrapper<AiOutpatientEmrTemplateSnapshot>()
                        .select(AiOutpatientEmrTemplateSnapshot::getIdSnapshot, AiOutpatientEmrTemplateSnapshot::getTemplateDefinition,
                            AiOutpatientEmrTemplateSnapshot::getParseResultJson, AiOutpatientEmrTemplateSnapshot::getFieldRulesJson)
                        .in(AiOutpatientEmrTemplateSnapshot::getIdSnapshot, legacyIds))) {
                setCounts(row, describeFields(row, editableFields(row)));
                legacy.put(row.getIdSnapshot(), row);
            }
        }
        List<String> ids = result.getRecords().stream().map(AiOutpatientEmrTemplateSnapshot::getIdSnapshot).collect(Collectors.toList());
        Set<String> baselines = ids.isEmpty() ? Collections.emptySet() : new HashSet<>(snapshotMapper.baselineIds(ids));
        List<OutpatientEmrTemplateSnapshotVO> records = new ArrayList<OutpatientEmrTemplateSnapshotVO>();
        for (AiOutpatientEmrTemplateSnapshot item : result.getRecords()) {
            AiOutpatientEmrTemplateSnapshot historical = legacy.get(item.getIdSnapshot());
            if (historical != null) {
                item.setAiFieldCount(historical.getAiFieldCount());
                item.setCustomPromptCount(historical.getCustomPromptCount());
            }
            OutpatientEmrTemplateSnapshotVO itemView = toView(item, false);
            itemView.setBaseline(baselines.contains(item.getIdSnapshot()));
            records.add(itemView);
        }
        return new PageResponse<OutpatientEmrTemplateSnapshotVO>(
            result.getCurrent(),
            result.getSize(),
            result.getTotal(),
            records
        );
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotVO get(String idSnapshot) {
        snapshotMapper.lockVersion(idSnapshot);
        return toView(requireSnapshot(idSnapshot), true);
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotVO updateMapping(
        String idSnapshot,
        OutpatientEmrTemplateMappingRequest request
    ) {
        AiOutpatientEmrTemplateSnapshot snapshot = lockForEdit(idSnapshot, request == null ? null : request.getExpectedRevision());
        ValidatedMappingUpdate validated = validateMappingUpdate(snapshot, request);
        AiOutpatientEmrTemplateMapping existing = findMapping(snapshot.getIdSnapshot(), validated.fieldId);
        if (existing != null && Objects.equals(existing.getRecordField(), validated.recordField)
            && Objects.equals(existing.getProjectionMode(), validated.projectionMode)) return toView(snapshot, true);
        if (existing == null) {
            AiOutpatientEmrTemplateMapping mapping = newMapping(snapshot.getIdSnapshot(), validated.fieldId, validated.recordField, validated.projectionMode);
            try {
                mappingMapper.insert(mapping);
            } catch (DuplicateKeyException duplicateKeyException) {
                AiOutpatientEmrTemplateMapping concurrent = findMapping(
                    snapshot.getIdSnapshot(),
                    validated.fieldId
                );
                if (concurrent == null) {
                    throw duplicateKeyException;
                }
                concurrent.setRecordField(validated.recordField);
                concurrent.setProjectionMode(validated.projectionMode);
                concurrent.setFgActive(ACTIVE);
                mappingMapper.updateById(concurrent);
            }
        } else {
            existing.setRecordField(validated.recordField);
            existing.setProjectionMode(validated.projectionMode);
            existing.setFgActive(ACTIVE);
            mappingMapper.update(null, new UpdateWrapper<AiOutpatientEmrTemplateMapping>()
                .eq("id_mapping", existing.getIdMapping()).set("record_field", validated.recordField)
                .set("projection_mode", validated.projectionMode).set("fg_active", ACTIVE));
        }
        saveVersion(snapshot, validated.fieldId, "mapping");
        return toView(snapshot, true);
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotVO clearMapping(String idSnapshot, String fieldId) {
        return clearMapping(idSnapshot, fieldId, null);
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotVO clearMapping(String idSnapshot, String fieldId, Long expectedRevision) {
        AiOutpatientEmrTemplateSnapshot snapshot = lockForEdit(idSnapshot, expectedRevision);
        String normalizedFieldId = requireText(fieldId, "fieldId", 512);
        OutpatientEmrTemplateParseSnapshot parseResult = editableFields(snapshot);
        requireField(parseResult, normalizedFieldId);
        AiOutpatientEmrTemplateMapping existing = findMapping(
            snapshot.getIdSnapshot(),
            normalizedFieldId
        );
        if (existing != null) {
            mappingMapper.deleteById(existing.getIdMapping());
            saveVersion(snapshot, normalizedFieldId, "restore-mapping");
        }
        return toView(snapshot, true);
    }

    private OutpatientEmrTemplateSnapshotReceipt versionReceipt(OutpatientEmrTemplateSnapshotRequest request,
            AiOutpatientEmrTemplateSnapshot snapshot, OutpatientEmrTemplateSnapshotReceipt receipt) {
        if (!"outpatient-emr-template-pair-snapshot.v2".equals(request.getSchemaVersion())) {
            requireLegacyCompatible(snapshot);
            return receipt;
        }
        boolean includeImported = !snapshot.getTemplateHash().equals(request.getTemplateHash());
        requireVisibilityCompatible(snapshot, request.getSupportsFieldVisibility(), includeImported);
        OutpatientEmrTemplateParseSnapshot parsed = readHistoricalFields(snapshot, includeImported);
        return new OutpatientPolicyReceipt(receipt, snapshot.getTemplateId(), parsed, fieldPolicy(snapshot, parsed));
    }

    private void requireVisibilityCompatible(AiOutpatientEmrTemplateSnapshot snapshot, Boolean supported, boolean includeImported) {
        if (!Boolean.TRUE.equals(supported) && settings(snapshot).values().stream().anyMatch(config -> !config.isVisible() && (includeImported || config.getImported() == null)))
            throw new ConflictException("OUTPATIENT_TEMPLATE_RULES_CLIENT_UPGRADE_REQUIRED", "此版本配置了字段展示，请升级客户端后重试");
    }

    private void requireLegacyCompatible(AiOutpatientEmrTemplateSnapshot snapshot) {
        if (!"enabled".equals(state(snapshot)) || settings(snapshot).values().stream().filter(rule -> rule.getImported() == null).anyMatch(rule ->
            rule.isDeleted() || !rule.isVisible() || !"inherit".equals(rule.getGenerationMode()) || rule.getMeaningOverride() != null
                || rule.getAdditionalConstraint() != null || rule.getCustomBody() != null))
            throw new ConflictException("OUTPATIENT_TEMPLATE_RULES_CLIENT_UPGRADE_REQUIRED", "此版本使用门诊字段规则，请升级客户端后重试");
    }

    private static String state(AiOutpatientEmrTemplateSnapshot snapshot) {
        return snapshot.getTemplateState() == null ? "enabled" : snapshot.getTemplateState();
    }

    private static long revision(AiOutpatientEmrTemplateSnapshot snapshot) {
        return snapshot.getPolicyRevision() == null ? 0L : snapshot.getPolicyRevision();
    }

    private Map<String,OutpatientFieldPolicy.Settings> settings(AiOutpatientEmrTemplateSnapshot snapshot) {
        if (!StringUtils.hasText(snapshot.getFieldRulesJson())) return new LinkedHashMap<>();
        try {
            return objectMapper.readValue(snapshot.getFieldRulesJson(), new TypeReference<LinkedHashMap<String,OutpatientFieldPolicy.Settings>>() {});
        } catch (JsonProcessingException ex) {
            throw new BusinessException("门诊字段规则存储格式错误");
        }
    }

    private void writeFieldSettings(AiOutpatientEmrTemplateSnapshot snapshot, Map<String, OutpatientFieldPolicy.Settings> rules) {
        try {
            snapshot.setFieldRulesJson(rules.isEmpty() ? null : objectMapper.writeValueAsString(rules));
        } catch (JsonProcessingException ex) {
            throw new BusinessException("字段配置序列化失败");
        }
    }

    private OutpatientEmrTemplateParseSnapshot editableFields(AiOutpatientEmrTemplateSnapshot snapshot) {
        OutpatientEmrTemplateParseSnapshot parsed = readParseResult(snapshot.getParseResultJson());
        validateParseResult(parsed);
        Map<String, OutpatientFieldPolicy.Settings> rules = settings(snapshot);
        parsed.getFields().removeIf(field -> rules.containsKey(field.getId()) && rules.get(field.getId()).isDeleted());
        parsed.getFields().addAll(importedFields(rules));
        return parsed;
    }

    private List<OutpatientEmrTemplateFieldSnapshot> importedFields(Map<String, OutpatientFieldPolicy.Settings> rules) {
        List<OutpatientEmrTemplateFieldSnapshot> result = new ArrayList<>();
        rules.forEach((id, config) -> {
            if (config.getImported() == null || config.isDeleted()) return;
            OutpatientEmrTemplateFieldSnapshot field = config.getImported().getField();
            if (field == null || !id.equals(field.getId())) throw new BusinessException("历史纳入字段身份不一致");
            validateField(field, "历史纳入字段", true);
            result.add(field);
        });
        return result;
    }

    private List<OutpatientFieldPolicy.Detail> describeFields(AiOutpatientEmrTemplateSnapshot snapshot, OutpatientEmrTemplateParseSnapshot parsed) {
        if (parsed.getFields().isEmpty()) return Collections.emptyList();
        List<OutpatientEmrTemplateFieldSnapshot> automatic = parsed.getFields();
        if (automatic.stream().anyMatch(field -> MANUAL_OVERRIDE_SOURCE.equals(field.getMappingSource()))) {
            OutpatientEmrTemplateParseSnapshot original = editableFields(snapshot);
            automatic = original.getFields();
        }
        OutpatientFieldRuleCompiler compiler = new OutpatientFieldRuleCompiler(objectMapper, snapshot.getTemplateDefinition(), automatic, settings(snapshot));
        Map<String, OutpatientEmrTemplateFieldSnapshot> automaticById = automatic.stream()
            .collect(Collectors.toMap(OutpatientEmrTemplateFieldSnapshot::getId, field -> field));
        List<OutpatientFieldPolicy.Detail> details = new ArrayList<>();
        for (OutpatientEmrTemplateFieldSnapshot effective : parsed.getFields()) {
            OutpatientFieldPolicy.Detail detail = compiler.describe(automaticById.get(effective.getId()));
            detail.setOriginalField(effective);
            details.add(detail);
        }
        return details;
    }

    private OutpatientFieldPolicy fieldPolicy(AiOutpatientEmrTemplateSnapshot snapshot, OutpatientEmrTemplateParseSnapshot parsed) {
        OutpatientFieldPolicy result = new OutpatientFieldPolicy();
        result.setTemplateState(state(snapshot));
        result.setRevision(revision(snapshot));
        Map<String, Boolean> visibility = new LinkedHashMap<>();
        Map<String, OutpatientFieldPolicy.Settings> config = settings(snapshot);
        for (OutpatientEmrTemplateFieldSnapshot field : parsed.getFields()) {
            OutpatientFieldPolicy.Settings rule = config.get(field.getId());
            if (rule != null && !rule.isVisible()) visibility.put(field.getId(), false);
        }
        result.setFieldVisibility(visibility);
        if ("enabled".equals(result.getTemplateState())) result.setFields(describeFields(snapshot, parsed).stream()
            .map(OutpatientFieldPolicy.Detail::getEffective).collect(Collectors.toList()));
        return result;
    }

    private static void setCounts(AiOutpatientEmrTemplateSnapshot snapshot, List<OutpatientFieldPolicy.Detail> details) {
        snapshot.setAiFieldCount((int) details.stream().filter(d -> d.getEffective().isAiSuitable()).count());
        snapshot.setCustomPromptCount((int) details.stream().filter(d -> "custom".equals(d.getEffective().getPromptSource())).count());
    }

    private static ConflictException revisionConflict() {
        return new ConflictException("OUTPATIENT_TEMPLATE_REVISION_CONFLICT", "版本配置已更新，请重新读取并核对草稿");
    }

    private AiOutpatientEmrTemplateSnapshot lockForEdit(String id, Long expected) {
        snapshotMapper.lockVersion(id);
        AiOutpatientEmrTemplateSnapshot snapshot = requireSnapshot(id);
        if ("deleted".equals(state(snapshot))) throw new BusinessException("已删除版本仅供查看");
        if (expected != null && expected != revision(snapshot)) throw revisionConflict();
        return snapshot;
    }

    private void saveVersion(AiOutpatientEmrTemplateSnapshot snapshot, String field, String action) {
        saveVersion(snapshot, field, action, Collections.emptyMap());
    }

    private void saveVersion(AiOutpatientEmrTemplateSnapshot snapshot, String field, String action, Map<String, Object> evidence) {
        OutpatientEmrTemplateParseSnapshot parsed = readHistoricalFields(snapshot);
        ValidatedParseResult counts = validateEffectiveParseResult(parsed);
        snapshot.setFieldCount(counts.fieldCount);
        snapshot.setWritableFieldCount(counts.writableFieldCount);
        snapshot.setDictionaryFieldCount(counts.dictionaryFieldCount);
        snapshot.setMappedFieldCount(counts.mappedFieldCount);
        setCounts(snapshot, describeFields(snapshot, parsed));
        snapshot.setPolicyRevision(revision(snapshot) + 1);
        snapshot.setUpdateTime(LocalDateTime.now());
        snapshotMapper.update(null, new UpdateWrapper<AiOutpatientEmrTemplateSnapshot>().eq("id_snapshot", snapshot.getIdSnapshot())
            .set("policy_revision", snapshot.getPolicyRevision()).set("template_state", state(snapshot))
            .set("field_count", snapshot.getFieldCount()).set("writable_field_count", snapshot.getWritableFieldCount())
            .set("dictionary_field_count", snapshot.getDictionaryFieldCount()).set("mapped_field_count", snapshot.getMappedFieldCount())
            .set("field_rules_json", snapshot.getFieldRulesJson()).set("ai_field_count", snapshot.getAiFieldCount())
            .set("custom_prompt_count", snapshot.getCustomPromptCount()).set("update_time", snapshot.getUpdateTime()));
        auditVersion(snapshot, field, action, evidence);
    }

    private void auditVersion(AiOutpatientEmrTemplateSnapshot snapshot, String field, String action, Map<String, Object> evidence) {
        AdminCurrentUser actor = AdminContextHolder.get();
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.putAll(evidence);
        audit.put("title", "门诊模板字段维护");
        audit.put("snapshotId", snapshot.getIdSnapshot());
        audit.put("templateId", snapshot.getTemplateId());
        audit.put("fieldId", field);
        audit.put("operatorId", actor.getIdUser());
        audit.put("revision", snapshot.getPolicyRevision());
        auditService.saveAdminOperation(snapshot.getIdOrg(), "outpatient-emr-template", action, audit);
    }

    public static long expectedRevision(JsonNode body) {
        JsonNode value = body == null ? null : body.get("expectedRevision");
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0)
            throw new BusinessException("expectedRevision 必须为非负整数");
        return value.longValue();
    }

    private OutpatientFieldPolicy.Detail candidate(AiOutpatientEmrTemplateSnapshot snapshot, JsonNode input,
                                                   Map<String,OutpatientFieldPolicy.Settings> values) {
        String id = requireText(OutpatientFieldRuleCompiler.nullableText(input, "fieldId", 512), "fieldId", 512);
        OutpatientFieldPolicy.Settings config = OutpatientFieldRuleCompiler.settings(input);
        OutpatientFieldPolicy.Settings previous = values.getOrDefault(id, new OutpatientFieldPolicy.Settings());
        if (!input.has("visible")) config.setVisible(previous.isVisible());
        config.setInitialMeaning(previous.getInitialMeaning());
        config.setImported(previous.getImported());
        OutpatientEmrTemplateParseSnapshot parsed = editableFields(snapshot);
        OutpatientEmrTemplateFieldSnapshot field = requireField(parsed, id);
        if (config.equals(new OutpatientFieldPolicy.Settings())) values.remove(id);
        else values.put(id, config);
        OutpatientFieldPolicy.Detail detail = new OutpatientFieldRuleCompiler(objectMapper, snapshot.getTemplateDefinition(), parsed.getFields(), values).describe(field);
        if ("ai".equals(config.getGenerationMode()) && detail.getRestriction() != null)
            throw new BusinessException(detail.getRestriction() + "不能开启 AI");
        return detail;
    }

    @Transactional
    public Map<String,Object> draftRule(String id, JsonNode input) {
        AiOutpatientEmrTemplateSnapshot snapshot = lockForEdit(id, expectedRevision(input));
        OutpatientFieldPolicy.Detail detail = candidate(snapshot, input, settings(snapshot));
        Map<String,Object> draft = new LinkedHashMap<>();
        draft.put("fieldId", detail.getEffective().getFieldId());
        draft.put("revision", revision(snapshot));
        draft.put("bodyDraft", detail.getDefaultBody());
        draft.put("resolvedPrompt", OutpatientFieldRuleCompiler.combine(detail.getDefaultBody(), detail.getSettings().getAdditionalConstraint(), detail.getFormatRule()));
        return draft;
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotVO saveRule(String id, JsonNode input) {
        AiOutpatientEmrTemplateSnapshot snapshot = lockForEdit(id, expectedRevision(input));
        Map<String,OutpatientFieldPolicy.Settings> previous = settings(snapshot);
        Map<String,OutpatientFieldPolicy.Settings> values = new LinkedHashMap<>(previous);
        OutpatientFieldPolicy.Detail detail = candidate(snapshot, input, values);
        if (!values.equals(previous)) {
            writeFieldSettings(snapshot, values);
            saveVersion(snapshot, detail.getEffective().getFieldId(), "writing-rule");
        }
        return toView(snapshot, true);
    }

    private AiOutpatientEmrTemplateSnapshot importBaseline(String id, Long expected) {
        requireSnapshot(id);
        if (!snapshotMapper.baselineIds(Collections.singletonList(id)).contains(id))
            throw new BusinessException("只能将历史字段纳入当前基准");
        return lockForEdit(id, expected);
    }

    private AiOutpatientEmrTemplateSnapshot requireImportSource(AiOutpatientEmrTemplateSnapshot baseline, String sourceId) {
        AiOutpatientEmrTemplateSnapshot source = requireSnapshot(sourceId);
        if (sourceId.equals(baseline.getIdSnapshot()) || !baseline.getIdOrg().equals(source.getIdOrg())
                || !baseline.getTemplateId().equals(source.getTemplateId()) || !"enabled".equals(state(source)))
            throw new BusinessException("请选择同机构同模板的已启用历史版本");
        return source;
    }

    @Transactional
    public List<OutpatientEmrTemplateSnapshotVO> importSources(String id) {
        AiOutpatientEmrTemplateSnapshot baseline = importBaseline(id, null);
        List<AiOutpatientEmrTemplateSnapshot> sources = snapshotMapper.selectList(new LambdaQueryWrapper<AiOutpatientEmrTemplateSnapshot>()
            .select(AiOutpatientEmrTemplateSnapshot::getIdSnapshot, AiOutpatientEmrTemplateSnapshot::getIdOrg,
                AiOutpatientEmrTemplateSnapshot::getTemplateId, AiOutpatientEmrTemplateSnapshot::getTemplateName,
                AiOutpatientEmrTemplateSnapshot::getTemplateHash, AiOutpatientEmrTemplateSnapshot::getTemplateState,
                AiOutpatientEmrTemplateSnapshot::getPolicyRevision, AiOutpatientEmrTemplateSnapshot::getFieldCount,
                AiOutpatientEmrTemplateSnapshot::getLastReceivedAt)
            .eq(AiOutpatientEmrTemplateSnapshot::getIdOrg, baseline.getIdOrg())
            .eq(AiOutpatientEmrTemplateSnapshot::getTemplateId, baseline.getTemplateId())
            .eq(AiOutpatientEmrTemplateSnapshot::getFgActive, ACTIVE)
            .ne(AiOutpatientEmrTemplateSnapshot::getIdSnapshot, id)
            .and(q -> q.eq(AiOutpatientEmrTemplateSnapshot::getTemplateState, "enabled").or().isNull(AiOutpatientEmrTemplateSnapshot::getTemplateState))
            .orderByDesc(AiOutpatientEmrTemplateSnapshot::getLastReceivedAt));
        return sources.stream().map(row -> {
            OutpatientEmrTemplateSnapshotVO item = toView(row, false);
            item.setBaseline(false);
            return item;
        }).collect(Collectors.toList());
    }

    private Set<String> registeredFieldIds(AiOutpatientEmrTemplateSnapshot baseline) {
        Set<String> ids = new HashSet<>(settings(baseline).keySet());
        for (OutpatientEmrTemplateFieldSnapshot field : readParseResult(baseline.getParseResultJson()).getFields()) ids.add(field.getId());
        return ids;
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotVO importSource(String id, String sourceId) {
        AiOutpatientEmrTemplateSnapshot baseline = importBaseline(id, null);
        requireImportSource(baseline, sourceId);
        snapshotMapper.lockVersion(sourceId);
        OutpatientEmrTemplateSnapshotVO source = toView(requireImportSource(baseline, sourceId), true);
        Set<String> registered = registeredFieldIds(baseline);
        source.setFields(source.getFields().stream().filter(f -> !registered.contains(f.getOriginalField().getId())).collect(Collectors.toList()));
        return source;
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotVO importFields(String id, JsonNode body) {
        long expected = expectedRevision(body);
        String sourceId = requireText(OutpatientFieldRuleCompiler.nullableText(body, "sourceSnapshotId", 32), "sourceSnapshotId", 32);
        JsonNode sourceRevision = body.path("sourceRevision");
        JsonNode selected = body.path("fields");
        if (body.size() != 4 || !sourceRevision.isIntegralNumber() || !sourceRevision.canConvertToLong()
                || sourceRevision.longValue() < 0 || !selected.isArray() || selected.size() == 0 || selected.size() > MAX_FIELD_COUNT)
            throw new BusinessException("历史版本、修订号及所选字段不能为空或超出范围");
        AiOutpatientEmrTemplateSnapshot baseline = importBaseline(id, expected);
        requireImportSource(baseline, sourceId);
        snapshotMapper.lockVersion(sourceId);
        AiOutpatientEmrTemplateSnapshot source = requireImportSource(baseline, sourceId);
        if (revision(source) != sourceRevision.longValue()) throw revisionConflict();
        OutpatientEmrTemplateSnapshotVO detail = toView(source, true);
        Map<String, OutpatientFieldPolicy.Detail> candidates = detail.getFields().stream()
            .collect(Collectors.toMap(f -> f.getOriginalField().getId(), f -> f));
        Map<String, OutpatientFieldPolicy.Settings> rules = settings(baseline);
        Set<String> registered = registeredFieldIds(baseline);
        Map<String, OutpatientEmrTemplateMappingOverrideVO> sourceMappings = detail.getMappingOverrides().stream()
            .collect(Collectors.toMap(OutpatientEmrTemplateMappingOverrideVO::getFieldId, mapping -> mapping));
        List<AiOutpatientEmrTemplateMapping> newMappings = new ArrayList<>();
        List<String> approved = new ArrayList<>();
        for (JsonNode item : selected) {
            if (!item.isObject() || item.size() != 2) throw new BusinessException("所选字段需包含 fieldId 和 meaning");
            String fieldId = requireText(item.path("fieldId").textValue(), "fieldId", 512);
            String meaning = requireText(OutpatientFieldRuleCompiler.nullableText(item, "meaning", 2000), "meaning", 2000);
            OutpatientFieldPolicy.Detail field = candidates.get(fieldId);
            if (field == null || !registered.add(fieldId)) throw new BusinessException("字段已存在、已删除或不属于可用来源: " + fieldId);
            OutpatientFieldPolicy.ImportedField imported = new OutpatientFieldPolicy.ImportedField();
            imported.setSourceSnapshotId(sourceId);
            imported.setSourceRevision(revision(source));
            OutpatientEmrTemplateFieldSnapshot original = field.getOriginalField();
            OutpatientEmrTemplateMappingOverrideVO override = sourceMappings.get(fieldId);
            if (override != null) {
                original.setRecordField(override.getAutomaticRecordField());
                original.setMappingSource(override.getAutomaticMappingSource());
                original.setProjectionMode(override.getAutomaticProjectionMode());
                newMappings.add(newMapping(id, fieldId, override.getRecordField(), override.getProjectionMode()));
            }
            imported.setField(original);
            imported.setDefaultAiSuitable(field.isDefaultAiSuitable());
            OutpatientFieldPolicy.Settings config = field.getSettings();
            config.setImported(imported);
            config.setInitialMeaning(meaning);
            config.setMeaningOverride(meaning);
            rules.put(fieldId, config);
            approved.add(fieldId);
        }
        writeFieldSettings(baseline, rules);
        // Reject a conflicting union as one transaction before any persistent change.
        OutpatientEmrTemplateParseSnapshot combined = editableFields(baseline);
        applyMappingOverrides(id, combined);
        for (AiOutpatientEmrTemplateMapping mapping : newMappings)
            applyMappingValue(requireField(combined, mapping.getFieldId()), mapping.getRecordField(), mapping.getProjectionMode());
        validateEffectiveParseResult(combined);
        newMappings.forEach(mappingMapper::insert);
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("sourceSnapshotId", sourceId);
        evidence.put("sourceRevision", revision(source));
        evidence.put("fieldIds", approved);
        saveVersion(baseline, null, "import-fields", evidence);
        return toView(baseline, true);
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotVO deleteField(String id, String fieldId, long expected) {
        String field = requireText(fieldId, "fieldId", 512);
        AiOutpatientEmrTemplateSnapshot snapshot = lockForEdit(id, expected);
        Map<String, OutpatientFieldPolicy.Settings> rules = settings(snapshot);
        if (rules.containsKey(field) && rules.get(field).isDeleted()) return toView(snapshot, true);
        requireField(editableFields(snapshot), field);
        OutpatientFieldPolicy.Settings removed = new OutpatientFieldPolicy.Settings();
        if (rules.containsKey(field)) removed.setImported(rules.get(field).getImported());
        removed.setDeleted(true);
        rules.put(field, removed);
        writeFieldSettings(snapshot, rules);
        mappingMapper.deleteFieldMapping(id, field);
        saveVersion(snapshot, field, "delete-field");
        return toView(snapshot, true);
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotVO changeState(String id, long expected, String target) {
        if (!Arrays.asList("enabled","disabled").contains(target)) throw new BusinessException("模板状态不支持");
        snapshotMapper.lockVersion(id);
        AiOutpatientEmrTemplateSnapshot snapshot = requireSnapshot(id);
        if (!target.equals(state(snapshot))) {
            if ("deleted".equals(state(snapshot))) throw new BusinessException("已删除版本仅供查看");
            if (expected != revision(snapshot)) throw revisionConflict();
            snapshot.setTemplateState(target);
            saveVersion(snapshot, null, target);
        }
        return toView(snapshot, true);
    }

    @Transactional
    public OutpatientEmrTemplateSnapshotVO delete(String id, long expected) {
        String normalizedId = requireText(id, "idSnapshot", 32);
        if (expected < 0) throw new BusinessException("expectedRevision 必须为非负整数");
        String org = adminOrgScope();
        snapshotMapper.lockVersion(normalizedId);
        AiOutpatientEmrTemplateSnapshot snapshot = snapshotMapper.selectById(normalizedId);
        OutpatientEmrTemplateSnapshotVO receipt = new OutpatientEmrTemplateSnapshotVO();
        receipt.setId(normalizedId);
        receipt.setTemplateState("deleted");
        receipt.setRevision(expected);
        if (snapshot == null) return receipt;
        if (org != null && !org.equals(snapshot.getIdOrg()))
            throw new ForbiddenException("OUTPATIENT_TEMPLATE_ORG_FORBIDDEN", "无权访问其他机构的模板");
        if ("deleted".equals(state(snapshot)) && DELETED_TEMPLATE_HTML.equals(snapshot.getTemplateHtml())) {
            receipt.setRevision(revision(snapshot));
            return receipt;
        }
        if (expected != revision(snapshot)) throw revisionConflict();
        mappingMapper.physicalDeleteBySnapshotId(normalizedId);
        snapshot.setPolicyRevision(revision(snapshot) + 1);
        snapshot.setTemplateState("deleted");
        snapshot.setTemplateHtml(DELETED_TEMPLATE_HTML);
        snapshot.setTemplateDefinition("[]");
        snapshot.setParseResultJson(EMPTY_PARSE);
        snapshot.setFieldRulesJson(null);
        snapshot.setFieldCount(0);
        snapshot.setWritableFieldCount(0);
        snapshot.setDictionaryFieldCount(0);
        snapshot.setMappedFieldCount(0);
        snapshot.setAiFieldCount(0);
        snapshot.setCustomPromptCount(0);
        // Keep the registration identity, including its first-received time and hash.
        snapshotMapper.update(null, new UpdateWrapper<AiOutpatientEmrTemplateSnapshot>().eq("id_snapshot", normalizedId)
            .set("template_state", "deleted").set("policy_revision", revision(snapshot))
            .set("template_html", DELETED_TEMPLATE_HTML).set("template_definition", "[]").set("parse_result_json", EMPTY_PARSE)
            .set("field_rules_json", null).set("field_count", 0).set("writable_field_count", 0)
            .set("dictionary_field_count", 0).set("mapped_field_count", 0).set("ai_field_count", 0)
            .set("custom_prompt_count", 0).set("update_time", LocalDateTime.now()));
        auditVersion(snapshot, null, "deleted", Collections.emptyMap());
        receipt.setRevision(snapshot.getPolicyRevision());
        return receipt;
    }

    private ValidatedSnapshot validate(AiDevice device,
                                       OutpatientEmrTemplateSnapshotRequest request) {
        if (device == null || !StringUtils.hasText(device.getIdDevice()) || !StringUtils.hasText(device.getIdOrg())) {
            throw new BusinessException("设备认证上下文缺失");
        }
        if (request == null) {
            throw new BusinessException("请求体不能为空");
        }
        assertNoUnknownFields(request, "请求");
        if (!"outpatient-emr-template-pair-snapshot.v2".equals(request.getSchemaVersion())) requireEquals(request.getSchemaVersion(), SNAPSHOT_SCHEMA, "schemaVersion");
        String templateId = requireText(request.getTemplateId(), "templateId", 128);
        String templateName = requireText(request.getTemplateName(), "templateName", 200);
        String templateHash = requireSha256(request.getTemplateHash(), "templateHash");
        if (request.getTemplateHtml() == null || request.getTemplateHtml().trim().isEmpty()) {
            throw new BusinessException("templateHtml 不能为空");
        }
        if (request.getTemplateDefinition() == null
            || request.getTemplateDefinition().trim().isEmpty()) {
            throw new BusinessException("templateDefinition 不能为空");
        }
        if (utf8Length(request.getTemplateHtml()) > MAX_TEMPLATE_SOURCE_BYTES) {
            throw new BusinessException("templateHtml 超过 1 MiB");
        }
        if (utf8Length(request.getTemplateDefinition()) > MAX_TEMPLATE_SOURCE_BYTES) {
            throw new BusinessException("templateDefinition 超过 1 MiB");
        }
        String actualHash = sha256(
            "outpatient-emr-template-pair.v1:"
                + sha256(request.getTemplateHtml())
                + ":"
                + sha256(request.getTemplateDefinition())
        );
        if (!templateHash.equals(actualHash)) {
            throw new BusinessException("templateHash 与模板对不匹配");
        }

        ValidatedParseResult parseResult = validateParseResult(request.getParseResult());

        return new ValidatedSnapshot(
            requireText(device.getIdOrg(), "idOrg", 32),
            templateId,
            templateName,
            templateHash,
            parseResult.json,
            parseResult.fieldCount,
            parseResult.writableFieldCount,
            parseResult.dictionaryFieldCount,
            parseResult.mappedFieldCount
        );
    }

    private ValidatedResolve validateResolve(
        AiDevice device,
        OutpatientEmrTemplateSnapshotResolveRequest request
    ) {
        if (device == null
            || !StringUtils.hasText(device.getIdDevice())
            || !StringUtils.hasText(device.getIdOrg())) {
            throw new BusinessException("设备认证上下文缺失");
        }
        if (request == null) {
            throw new BusinessException("请求体不能为空");
        }
        assertNoUnknownFields(request, "请求");
        if (!"outpatient-emr-template-pair-resolve.v2".equals(request.getSchemaVersion())) requireEquals(request.getSchemaVersion(), RESOLVE_SCHEMA, "schemaVersion");
        return new ValidatedResolve(
            requireText(device.getIdOrg(), "idOrg", 32),
            requireText(request.getTemplateId(), "templateId", 128),
            requireSha256(request.getTemplateHash(), "templateHash")
        );
    }

    /** Validates an immutable automatic parse as registered by the client. */
    private ValidatedParseResult validateParseResult(
        OutpatientEmrTemplateParseSnapshot parseResult
    ) {
        return validateParseResult(parseResult, false);
    }

    /** Validates a parse after manual mapping overrides were overlaid in memory. */
    private ValidatedParseResult validateEffectiveParseResult(
        OutpatientEmrTemplateParseSnapshot parseResult
    ) {
        return validateParseResult(parseResult, true);
    }

    private ValidatedParseResult validateParseResult(
        OutpatientEmrTemplateParseSnapshot parseResult,
        boolean allowManualOverride
    ) {
        if (parseResult == null) {
            throw new BusinessException("parseResult 不能为空");
        }
        assertNoUnknownFields(parseResult, "parseResult");
        requireEquals(parseResult.getSchemaVersion(), PARSE_SCHEMA, "parseResult.schemaVersion");
        List<OutpatientEmrTemplateFieldSnapshot> fields = parseResult.getFields();
        if (fields == null || (!allowManualOverride && fields.isEmpty())) {
            throw new BusinessException("parseResult.fields 不能为空");
        }
        if (fields.size() > MAX_FIELD_COUNT) {
            throw new BusinessException("parseResult.fields 超过 2000 个");
        }

        int writableFieldCount = 0;
        int dictionaryFieldCount = 0;
        int mappedFieldCount = 0;
        Set<String> fieldIds = new HashSet<String>();
        for (int index = 0; index < fields.size(); index += 1) {
            OutpatientEmrTemplateFieldSnapshot field = fields.get(index);
            String path = "parseResult.fields[" + index + "]";
            validateField(field, path, allowManualOverride);
            if (!fieldIds.add(field.getId())) {
                throw new BusinessException("parseResult.fields 存在重复 id: " + field.getId());
            }
            if (!Boolean.TRUE.equals(field.getReadonly())) writableFieldCount++;
            if (!field.getDictionaryItems().isEmpty()) dictionaryFieldCount++;
            if (field.getRecordField() != null) mappedFieldCount++;
        }
        validateRecordFieldOwnership(fields);

        String parseResultJson = writeParseResult(parseResult);
        if (utf8Length(parseResultJson) > MAX_PARSE_RESULT_BYTES) {
            throw new BusinessException("parseResult 超过 2 MiB");
        }

        return new ValidatedParseResult(
            parseResultJson,
            fields.size(),
            writableFieldCount,
            dictionaryFieldCount,
            mappedFieldCount
        );
    }

    private void validateField(OutpatientEmrTemplateFieldSnapshot field, String path, boolean allowManualOverride) {
        if (field == null) {
            throw new BusinessException(path + " 不能为空");
        }
        assertNoUnknownFields(field, path);
        requireText(field.getId(), path + ".id", 512);
        requireText(field.getName(), path + ".name", 512);
        requireText(field.getType(), path + ".type", 64);
        requireText(field.getArticleTemplateId(), path + ".articleTemplateId", 512);
        requireText(field.getArticleId(), path + ".articleId", 512);
        requireText(field.getArticleName(), path + ".articleName", 512);
        // A chapter label is display text. Keep its original whitespace in the stored snapshot.
        if (!StringUtils.hasText(field.getArticleDefinitionName())) {
            throw new BusinessException(path + ".articleDefinitionName 不能为空");
        }
        if (field.getReadonly() == null || field.getAiSuitable() == null) {
            throw new BusinessException(path + ".readonly/aiSuitable 不能为空");
        }
        requireTextIncludingEmpty(field.getBaselineValue(), path + ".baselineValue", 262144);
        requireTextIncludingEmpty(
            field.getBaselineDictionaryValue(),
            path + ".baselineDictionaryValue",
            262144
        );
        List<OutpatientEmrTemplateDictionaryItemSnapshot> dictionaryItems = field.getDictionaryItems();
        if (dictionaryItems == null) {
            throw new BusinessException(path + ".dictionaryItems 不能为空");
        }
        validateDictionaryItems(dictionaryItems, path);

        String mappingSource = requireText(field.getMappingSource(), path + ".mappingSource", 64);
        boolean manualOverride = MANUAL_OVERRIDE_SOURCE.equals(mappingSource);
        if (manualOverride ? !allowManualOverride : !MAPPING_SOURCES.contains(mappingSource)) {
            throw new BusinessException(path + ".mappingSource 不支持");
        }
        String recordField = requireNullableText(
            field.getRecordField(),
            path + ".recordField",
            64
        );
        String projectionMode = requireNullableText(
            field.getProjectionMode(),
            path + ".projectionMode",
            64
        );
        if (recordField == null) {
            if (!"unmapped".equals(mappingSource) || projectionMode != null) {
                throw new BusinessException(path + " 未映射字段的 mappingSource/projectionMode 不一致");
            }
        } else {
            if (!RECORD_FIELDS.contains(recordField)) {
                throw new BusinessException(path + ".recordField 不支持");
            }
            if ("unmapped".equals(mappingSource)) {
                throw new BusinessException(path + ".mappingSource 与 recordField 不一致");
            }
            if (!PROJECTION_MODES.contains(projectionMode)) {
                throw new BusinessException(path + ".projectionMode 不支持");
            }
        }
    }

    private ValidatedMappingUpdate validateMappingUpdate(
        AiOutpatientEmrTemplateSnapshot snapshot,
        OutpatientEmrTemplateMappingRequest request
    ) {
        if (request == null) {
            throw new BusinessException("请求体不能为空");
        }
        assertNoUnknownFields(request, "请求");
        String fieldId = requireText(request.getFieldId(), "fieldId", 512);
        String mappingStatus = requireText(request.getMappingStatus(), "mappingStatus", 16);
        String recordField;
        String projectionMode;
        if (MAPPING_STATUS_MAPPED.equals(mappingStatus)) {
            recordField = requireText(request.getRecordField(), "recordField", 64);
            projectionMode = requireText(request.getProjectionMode(), "projectionMode", 64);
            if (!RECORD_FIELDS.contains(recordField)) {
                throw new BusinessException("recordField 不支持");
            }
            if (!PROJECTION_MODES.contains(projectionMode)) {
                throw new BusinessException("projectionMode 不支持");
            }
        } else if (MAPPING_STATUS_UNMAPPED.equals(mappingStatus)) {
            if (request.getRecordField() != null || request.getProjectionMode() != null) {
                throw new BusinessException("unmapped 映射的 recordField/projectionMode 必须为 null");
            }
            recordField = null;
            projectionMode = null;
        } else {
            throw new BusinessException("mappingStatus 只支持 mapped 或 unmapped");
        }

        OutpatientEmrTemplateParseSnapshot parseResult = editableFields(snapshot);
        applyMappingOverrides(snapshot.getIdSnapshot(), parseResult);
        OutpatientEmrTemplateFieldSnapshot field = requireField(parseResult, fieldId);
        applyMappingValue(field, recordField, projectionMode);
        validateEffectiveParseResult(parseResult);
        return new ValidatedMappingUpdate(fieldId, recordField, projectionMode);
    }

    private void validateRecordFieldOwnership(List<OutpatientEmrTemplateFieldSnapshot> fields) {
        for (Map.Entry<String, List<String>> conflict : conflictingOwners(fields).entrySet()) {
            throw new BusinessException("标准字段 " + conflict.getKey() + " 存在重复映射: " + String.join("、", conflict.getValue()));
        }
    }

    private Map<String, List<String>> conflictingOwners(Iterable<OutpatientEmrTemplateFieldSnapshot> fields) {
        Map<String, List<String>> conflicts = new LinkedHashMap<>();

        Map<String, List<OutpatientEmrTemplateFieldSnapshot>> owners =
            new LinkedHashMap<String, List<OutpatientEmrTemplateFieldSnapshot>>();
        for (OutpatientEmrTemplateFieldSnapshot field : fields) {
            if (field.getRecordField() == null) {
                continue;
            }
            List<OutpatientEmrTemplateFieldSnapshot> mappedFields = owners.get(field.getRecordField());
            if (mappedFields == null) {
                mappedFields = new ArrayList<OutpatientEmrTemplateFieldSnapshot>();
                owners.put(field.getRecordField(), mappedFields);
            }
            mappedFields.add(field);
        }
        for (Map.Entry<String, List<OutpatientEmrTemplateFieldSnapshot>> entry : owners.entrySet()) {
            List<OutpatientEmrTemplateFieldSnapshot> mappedFields = entry.getValue();
            if (mappedFields.size() <= 1) {
                continue;
            }
            String articleId = mappedFields.get(0).getArticleId();
            boolean validComposition = StringUtils.hasText(articleId);
            for (OutpatientEmrTemplateFieldSnapshot field : mappedFields) {
                if (!articleId.equals(field.getArticleId())
                    || !"section-compose".equals(field.getProjectionMode())) {
                    validComposition = false;
                    break;
                }
            }
            if (!validComposition) {
                List<String> fieldIds = new ArrayList<String>();
                for (OutpatientEmrTemplateFieldSnapshot field : mappedFields) {
                    fieldIds.add(field.getId());
                }
                conflicts.put(entry.getKey(), fieldIds);
            }
        }
        return conflicts;
    }

    private List<OutpatientEmrTemplateMappingOverrideVO> applyMappingOverrides(
        String idSnapshot,
        OutpatientEmrTemplateParseSnapshot parseResult
    ) {
        Map<String, OutpatientEmrTemplateFieldSnapshot> fieldsById =
            new LinkedHashMap<String, OutpatientEmrTemplateFieldSnapshot>();
        for (OutpatientEmrTemplateFieldSnapshot field : parseResult.getFields()) {
            fieldsById.put(field.getId(), field);
        }
        List<OutpatientEmrTemplateMappingOverrideVO> views =
            new ArrayList<OutpatientEmrTemplateMappingOverrideVO>();
        for (AiOutpatientEmrTemplateMapping mapping : listMappings(idSnapshot)) {
            OutpatientEmrTemplateFieldSnapshot field = fieldsById.get(mapping.getFieldId());
            if (field == null) {
                throw new BusinessException("门诊模板字段映射引用了不存在的字段: " + mapping.getFieldId());
            }
            OutpatientEmrTemplateMappingOverrideVO view =
                new OutpatientEmrTemplateMappingOverrideVO();
            view.setFieldId(mapping.getFieldId());
            view.setMappingStatus(
                mapping.getRecordField() == null ? MAPPING_STATUS_UNMAPPED : MAPPING_STATUS_MAPPED
            );
            view.setRecordField(mapping.getRecordField());
            view.setProjectionMode(mapping.getProjectionMode());
            view.setAutomaticRecordField(field.getRecordField());
            view.setAutomaticMappingSource(field.getMappingSource());
            view.setAutomaticProjectionMode(field.getProjectionMode());
            view.setUpdatedAt(toEpochMillis(
                mapping.getUpdateTime() == null ? mapping.getInsertTime() : mapping.getUpdateTime()
            ));
            views.add(view);
            applyMappingValue(field, mapping.getRecordField(), mapping.getProjectionMode());
        }
        return views;
    }

    private void applyMappingValue(OutpatientEmrTemplateFieldSnapshot field,
                                   String recordField,
                                   String projectionMode) {
        field.setRecordField(recordField);
        field.setProjectionMode(projectionMode);
        if (recordField == null) {
            field.setMappingSource("unmapped");
        } else {
            field.setMappingSource(MANUAL_OVERRIDE_SOURCE);
        }
    }

    private OutpatientEmrTemplateFieldSnapshot requireField(
        OutpatientEmrTemplateParseSnapshot parseResult,
        String fieldId
    ) {
        for (OutpatientEmrTemplateFieldSnapshot field : parseResult.getFields()) {
            if (fieldId.equals(field.getId())) {
                return field;
            }
        }
        throw new BusinessException("门诊模板字段不存在: " + fieldId);
    }

    private AiOutpatientEmrTemplateMapping newMapping(String id, String fieldId, String recordField, String projectionMode) {
        AiOutpatientEmrTemplateMapping mapping = new AiOutpatientEmrTemplateMapping();
        mapping.setIdMapping(UUID.randomUUID().toString().replace("-", ""));
        mapping.setIdSnapshot(id);
        mapping.setFieldId(fieldId);
        mapping.setRecordField(recordField);
        mapping.setProjectionMode(projectionMode);
        mapping.setFgActive(ACTIVE);
        return mapping;
    }

    private List<AiOutpatientEmrTemplateMapping> listMappings(String idSnapshot) {
        List<AiOutpatientEmrTemplateMapping> mappings = mappingMapper.selectList(
            new LambdaQueryWrapper<AiOutpatientEmrTemplateMapping>()
                .eq(AiOutpatientEmrTemplateMapping::getIdSnapshot, idSnapshot)
                .eq(AiOutpatientEmrTemplateMapping::getFgActive, ACTIVE)
                .orderByAsc(AiOutpatientEmrTemplateMapping::getFieldId)
        );
        return mappings == null ? Collections.<AiOutpatientEmrTemplateMapping>emptyList() : mappings;
    }

    private AiOutpatientEmrTemplateMapping findMapping(String idSnapshot, String fieldId) {
        List<AiOutpatientEmrTemplateMapping> mappings = mappingMapper.selectList(
            new LambdaQueryWrapper<AiOutpatientEmrTemplateMapping>()
                .eq(AiOutpatientEmrTemplateMapping::getIdSnapshot, idSnapshot)
                .eq(AiOutpatientEmrTemplateMapping::getFieldId, fieldId)
                .eq(AiOutpatientEmrTemplateMapping::getFgActive, ACTIVE)
        );
        return mappings == null || mappings.isEmpty() ? null : mappings.get(0);
    }

    private String adminOrgScope() {
        AdminCurrentUser actor = AdminContextHolder.get();
        if (actor == null) throw new ForbiddenException("ADMIN_REQUIRED", "请先登录管理端");
        if (!"BBP".equals(actor.getAuthProvider()) && actor.getRoles() != null
                && actor.getRoles().contains("SYSTEM_ADMIN")) return null;
        if (StringUtils.hasText(actor.getIdOrg())) return actor.getIdOrg();
        throw new ForbiddenException("OUTPATIENT_TEMPLATE_ORG_FORBIDDEN", "当前账号缺少模板访问机构");
    }

    private AiOutpatientEmrTemplateSnapshot requireSnapshot(String idSnapshot) {
        String normalizedId = requireText(idSnapshot, "idSnapshot", 32);
        AiOutpatientEmrTemplateSnapshot entity = snapshotMapper.selectById(normalizedId);
        if (entity == null || !ACTIVE.equals(entity.getFgActive())) {
            throw new BusinessException("门诊模板解析记录不存在");
        }
        String org = adminOrgScope();
        if (org != null && !org.equals(entity.getIdOrg()))
            throw new ForbiddenException("OUTPATIENT_TEMPLATE_ORG_FORBIDDEN", "无权访问其他机构的模板");
        return entity;
    }

    private void validateDictionaryItems(List<OutpatientEmrTemplateDictionaryItemSnapshot> items,
                                         String fieldPath) {
        Set<String> tokens = new HashSet<String>();
        for (int index = 0; index < items.size(); index += 1) {
            OutpatientEmrTemplateDictionaryItemSnapshot item = items.get(index);
            String path = fieldPath + ".dictionaryItems[" + index + "]";
            if (item == null) {
                throw new BusinessException(path + " 不能为空");
            }
            assertNoUnknownFields(item, path);
            requireTextIncludingEmpty(item.getValue(), path + ".value", 2048);
            String text = requireText(item.getText(), path + ".text", 2048);
            for (String token : new HashSet<String>(Arrays.asList(item.getValue(), text))) {
                if (!tokens.add(token)) {
                    throw new BusinessException(fieldPath + ".dictionaryItems 存在重复匹配项: " + token);
                }
            }
        }
    }

    private void applySnapshot(AiOutpatientEmrTemplateSnapshot entity,
                               AiDevice device,
                               OutpatientEmrTemplateSnapshotRequest request,
                               ValidatedSnapshot validated,
                               LocalDateTime receivedAt) {
        entity.setIdRegion(trimToNull(device.getIdRegion()));
        entity.setIdDevice(device.getIdDevice().trim());
        entity.setCdDevice(truncate(trimToNull(device.getCdDevice()), 128));
        entity.setTemplateId(validated.templateId);
        entity.setTemplateName(validated.templateName);
        entity.setTemplateHtml(request.getTemplateHtml());
        entity.setTemplateDefinition(request.getTemplateDefinition());
        entity.setParseResultJson(validated.parseResultJson);
        entity.setFieldCount(Integer.valueOf(validated.fieldCount));
        entity.setWritableFieldCount(Integer.valueOf(validated.writableFieldCount));
        entity.setDictionaryFieldCount(Integer.valueOf(validated.dictionaryFieldCount));
        entity.setMappedFieldCount(Integer.valueOf(validated.mappedFieldCount));
        entity.setLastReceivedAt(receivedAt);
        entity.setFgActive(ACTIVE);
    }

    private AiOutpatientEmrTemplateSnapshot registeredSnapshot(String org, String templateId) {
        List<AiOutpatientEmrTemplateSnapshot> versions = snapshotMapper.selectList(
            new LambdaQueryWrapper<AiOutpatientEmrTemplateSnapshot>()
                .select(AiOutpatientEmrTemplateSnapshot::getIdSnapshot)
                .eq(AiOutpatientEmrTemplateSnapshot::getIdOrg, org)
                .eq(AiOutpatientEmrTemplateSnapshot::getTemplateId, templateId)
                .eq(AiOutpatientEmrTemplateSnapshot::getFgActive, ACTIVE)
                .orderByAsc(AiOutpatientEmrTemplateSnapshot::getLastReceivedAt, AiOutpatientEmrTemplateSnapshot::getIdSnapshot)
        );
        if (versions.isEmpty()) return null;
        String id = requireText(versions.get(0).getIdSnapshot(), "历史解析.id", 32);
        snapshotMapper.lockVersion(id);
        AiOutpatientEmrTemplateSnapshot row = snapshotMapper.selectById(id);
        if (row == null) return null;
        if (!org.equals(row.getIdOrg()) || !templateId.equals(row.getTemplateId()) || !id.equals(row.getIdSnapshot()))
            throw new BusinessException("历史模板解析身份与查询不一致");
        requireSha256(row.getTemplateHash(), "历史解析.templateHash");
        return row;
    }

    private OutpatientEmrTemplateSnapshotVO toView(AiOutpatientEmrTemplateSnapshot entity,
                                                    boolean includeDetail) {
        OutpatientEmrTemplateSnapshotVO view = new OutpatientEmrTemplateSnapshotVO();
        view.setId(entity.getIdSnapshot());
        if (includeDetail) view.setBaseline(snapshotMapper.baselineIds(Collections.singletonList(entity.getIdSnapshot()))
            .contains(entity.getIdSnapshot()));
        view.setRevision(revision(entity));
        view.setTemplateState(state(entity));
        view.setRuleSetVersion(OutpatientFieldPolicy.RULE_SET);
        view.setAiFieldCount(entity.getAiFieldCount());
        view.setCustomPromptCount(entity.getCustomPromptCount());
        view.setIdOrg(entity.getIdOrg());
        view.setIdRegion(entity.getIdRegion());
        view.setIdDevice(entity.getIdDevice());
        view.setCdDevice(entity.getCdDevice());
        view.setTemplateId(entity.getTemplateId());
        view.setTemplateName(entity.getTemplateName());
        view.setTemplateHash(entity.getTemplateHash());
        view.setFieldCount(entity.getFieldCount());
        view.setWritableFieldCount(entity.getWritableFieldCount());
        view.setDictionaryFieldCount(entity.getDictionaryFieldCount());
        view.setMappedFieldCount(entity.getMappedFieldCount());
        view.setReceivedAt(toEpochMillis(entity.getLastReceivedAt()));
        view.setCreatedAt(toEpochMillis(entity.getInsertTime()));
        view.setUpdatedAt(toEpochMillis(entity.getUpdateTime()));
        if (includeDetail && "deleted".equals(state(entity))) {
            view.setTemplateHtml("");
            view.setTemplateDefinition("[]");
            view.setFields(Collections.emptyList());
            view.setParseResult(readParseResult(EMPTY_PARSE));
            view.setMappingOverrides(Collections.emptyList());
        } else if (includeDetail) {
            view.setTemplateHtml(entity.getTemplateHtml());
            view.setTemplateDefinition(entity.getTemplateDefinition());
            OutpatientEmrTemplateParseSnapshot parseResult = editableFields(entity);
            List<OutpatientEmrTemplateMappingOverrideVO> overrides = applyMappingOverrides(
                entity.getIdSnapshot(),
                parseResult
            );
            ValidatedParseResult validated = validateEffectiveParseResult(parseResult);
            view.setParseResult(parseResult);
            List<OutpatientFieldPolicy.Detail> details = describeFields(entity, parseResult);
            setCounts(entity, details);
            view.setAiFieldCount(entity.getAiFieldCount());
            view.setCustomPromptCount(entity.getCustomPromptCount());
            view.setFields(details);
            view.setMappingOverrides(overrides);
            view.setMappedFieldCount(Integer.valueOf(validated.mappedFieldCount));
        }
        return view;
    }

    private OutpatientEmrTemplateParseSnapshot readParseResult(String value) {
        if (!StringUtils.hasText(value)) {
            throw new BusinessException("门诊模板解析快照缺失");
        }
        try {
            return objectMapper.readValue(value, OutpatientEmrTemplateParseSnapshot.class);
        } catch (JsonProcessingException ex) {
            throw new BusinessException("门诊模板解析快照损坏");
        }
    }

    /** Resolve an immutable version without repairing or resaving its stored source. */
    private OutpatientEmrTemplateParseSnapshot readHistoricalFields(AiOutpatientEmrTemplateSnapshot entity) {
        return readHistoricalFields(entity, true);
    }

    private OutpatientEmrTemplateParseSnapshot readHistoricalFields(AiOutpatientEmrTemplateSnapshot entity, boolean includeImported) {
        String json = entity.getParseResultJson();
        if (!StringUtils.hasText(json)) throw new BusinessException("门诊模板解析快照缺失");
        if (utf8Length(json) > MAX_PARSE_RESULT_BYTES) throw new BusinessException("parseResult 超过 2 MiB");
        JsonNode root;
        try {
            root = objectMapper.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(json);
        } catch (JsonProcessingException ex) {
            throw new BusinessException("门诊模板解析快照损坏");
        }
        if (!root.isObject() || !PARSE_SCHEMA.equals(root.path("schemaVersion").textValue())) {
            throw new BusinessException("历史模板解析 schemaVersion 不支持");
        }
        JsonNode rows = root.path("fields");
        if (!rows.isArray() || rows.size() == 0 || rows.size() > MAX_FIELD_COUNT || root.size() != 2) {
            throw new BusinessException("parseResult.fields 或快照结构损坏");
        }
        Map<String, OutpatientFieldPolicy.Settings> configs = settings(entity);
        Set<String> deleted = configs.entrySet().stream().filter(entry -> entry.getValue().isDeleted())
            .map(Map.Entry::getKey).collect(Collectors.toSet());
        Set<String> seen = new HashSet<>();
        Set<String> duplicates = new HashSet<>();
        for (JsonNode row : rows) {
            String id = row.path("id").textValue();
            if (id != null && !seen.add(id)) duplicates.add(id);
        }
        Map<String, OutpatientEmrTemplateFieldSnapshot> fields = new LinkedHashMap<>();
        Set<String> disputedTargets = new HashSet<>();
        int activeRows = 0;
        for (JsonNode row : rows) {
            String id = row.path("id").textValue();
            if (deleted.contains(id)) continue;
            activeRows++;
            if (id != null && !duplicates.contains(id) && row.path("readonly").isBoolean()
                && (!row.has("aiSuitable") || row.path("aiSuitable").isBoolean())) {
                try {
                    OutpatientEmrTemplateFieldSnapshot field = objectMapper.treeToValue(row, OutpatientEmrTemplateFieldSnapshot.class);
                    // Older snapshots can omit this advisory annotation. The HTML and readonly flag govern editability.
                    if (field.getAiSuitable() == null) field.setAiSuitable(false);
                    validateField(field, "parseResult.fields", false);
                    fields.put(id, field);
                    continue;
                } catch (JsonProcessingException | BusinessException ex) {
                    // A malformed stored field cannot grant another row ownership of its target.
                }
            }
            if (row.path("recordField").isTextual()) disputedTargets.add(row.get("recordField").textValue());
        }

        if (includeImported) {
            for (OutpatientEmrTemplateFieldSnapshot imported : importedFields(configs)) {
                if (seen.contains(imported.getId())) throw new BusinessException("历史纳入字段与基准字段重复");
                fields.put(imported.getId(), imported);
                activeRows++;
            }
        }
        Set<String> overridden = new HashSet<>();
        Set<String> ambiguousMappings = new HashSet<>();
        for (AiOutpatientEmrTemplateMapping mapping : listMappings(entity.getIdSnapshot())) {
            String id = mapping.getFieldId();
            if (deleted.contains(id) || (!includeImported && configs.containsKey(id) && configs.get(id).getImported() != null)) continue;
            OutpatientEmrTemplateFieldSnapshot field = fields.get(id);
            if (field == null || !overridden.add(id)) {
                if (field != null) {
                    disputedTargets.add(field.getRecordField());
                    ambiguousMappings.add(id);
                }
                disputedTargets.add(mapping.getRecordField());
                continue;
            }
            applyMappingValue(field, mapping.getRecordField(), mapping.getProjectionMode());
            try {
                validateField(field, "parseResult.fields", true);
            } catch (BusinessException ex) {
                disputedTargets.add(mapping.getRecordField());
                ambiguousMappings.add(id);
            }
        }
        for (String id : ambiguousMappings) applyMappingValue(fields.get(id), null, null);
        disputedTargets.addAll(conflictingOwners(fields.values()).keySet());
        for (OutpatientEmrTemplateFieldSnapshot field : fields.values()) {
            if (field.getRecordField() != null && disputedTargets.contains(field.getRecordField())) {
                applyMappingValue(field, null, null);
            }
        }
        boolean partial = fields.size() != activeRows || !disputedTargets.isEmpty() || !ambiguousMappings.isEmpty();
        if (partial && fields.values().stream().noneMatch(field -> !field.getReadonly())) {
            throw new BusinessException("历史模板解析无可用生成字段");
        }
        OutpatientEmrTemplateParseSnapshot result = new OutpatientEmrTemplateParseSnapshot();
        result.setSchemaVersion(PARSE_SCHEMA);
        result.setFields(new ArrayList<>(fields.values()));
        return result;
    }

    private String writeParseResult(OutpatientEmrTemplateParseSnapshot value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new BusinessException("parseResult 无法序列化");
        }
    }

    private void assertNoUnknownFields(StrictOutpatientEmrSnapshotDto value, String path) {
        if (value != null && !value.getUnknownFields().isEmpty()) {
            throw new BusinessException(path + " 包含未支持字段: " + value.getUnknownFields().keySet());
        }
    }

    private String requireText(String value, String fieldName, int maxLength) {
        String normalized = trimToNull(value);
        if (normalized == null) {
            throw new BusinessException(fieldName + " 不能为空");
        }
        if (!normalized.equals(value)) {
            throw new BusinessException(fieldName + " 不能包含首尾空白");
        }
        if (normalized.length() > maxLength) {
            throw new BusinessException(fieldName + " 超过长度限制");
        }
        return normalized;
    }

    private void requireEquals(String actual, String expected, String fieldName) {
        if (!expected.equals(actual)) {
            throw new BusinessException(fieldName + " 只支持 " + expected);
        }
    }

    private String requireSha256(String value, String fieldName) {
        String normalized = requireText(value, fieldName, 64).toLowerCase(Locale.ROOT);
        if (!SHA256_PATTERN.matcher(normalized).matches() || !normalized.equals(value)) {
            throw new BusinessException(fieldName + " 必须是 64 位小写 SHA-256");
        }
        return normalized;
    }

    private void requireTextIncludingEmpty(String value, String fieldName, int maxLength) {
        if (value == null) {
            throw new BusinessException(fieldName + " 不能为空，空值请使用空字符串");
        }
        if (!value.equals(value.trim())) {
            throw new BusinessException(fieldName + " 不能包含首尾空白");
        }
        if (value.length() > maxLength) {
            throw new BusinessException(fieldName + " 超过长度限制");
        }
    }

    private String requireNullableText(String value, String fieldName, int maxLength) {
        if (value == null) {
            return null;
        }
        if (!StringUtils.hasText(value)) {
            throw new BusinessException(fieldName + " 空值必须使用 null");
        }
        if (!value.equals(value.trim())) {
            throw new BusinessException(fieldName + " 不能包含首尾空白");
        }
        if (value.length() > maxLength) {
            throw new BusinessException(fieldName + " 超过长度限制");
        }
        return value;
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(bytes.length * 2);
            for (byte item : bytes) {
                builder.append(String.format("%02x", item & 0xff));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private Long toEpochMillis(LocalDateTime value) {
        return value == null ? null : Long.valueOf(value.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
    }

    private static Set<String> unmodifiableSet(String... values) {
        return Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(values)));
    }

    private static final class ValidatedSnapshot {
        private final String idOrg;
        private final String templateId;
        private final String templateName;
        private final String templateHash;
        private final String parseResultJson;
        private final int fieldCount;
        private final int writableFieldCount;
        private final int dictionaryFieldCount;
        private final int mappedFieldCount;

        private ValidatedSnapshot(String idOrg,
                                  String templateId,
                                  String templateName,
                                  String templateHash,
                                  String parseResultJson,
                                  int fieldCount,
                                  int writableFieldCount,
                                  int dictionaryFieldCount,
                                  int mappedFieldCount) {
            this.idOrg = idOrg;
            this.templateId = templateId;
            this.templateName = templateName;
            this.templateHash = templateHash;
            this.parseResultJson = parseResultJson;
            this.fieldCount = fieldCount;
            this.writableFieldCount = writableFieldCount;
            this.dictionaryFieldCount = dictionaryFieldCount;
            this.mappedFieldCount = mappedFieldCount;
        }
    }

    private static final class ValidatedResolve {
        private final String idOrg;
        private final String templateId;
        private final String templateHash;

        private ValidatedResolve(String idOrg,
                                 String templateId,
                                 String templateHash) {
            this.idOrg = idOrg;
            this.templateId = templateId;
            this.templateHash = templateHash;
        }
    }

    private static final class ValidatedParseResult {
        private final String json;
        private final int fieldCount;
        private final int writableFieldCount;
        private final int dictionaryFieldCount;
        private final int mappedFieldCount;

        private ValidatedParseResult(String json,
                                     int fieldCount,
                                     int writableFieldCount,
                                     int dictionaryFieldCount,
                                     int mappedFieldCount) {
            this.json = json;
            this.fieldCount = fieldCount;
            this.writableFieldCount = writableFieldCount;
            this.dictionaryFieldCount = dictionaryFieldCount;
            this.mappedFieldCount = mappedFieldCount;
        }
    }

    private static final class ValidatedMappingUpdate {
        private final String fieldId;
        private final String recordField;
        private final String projectionMode;

        private ValidatedMappingUpdate(String fieldId,
                                       String recordField,
                                       String projectionMode) {
            this.fieldId = fieldId;
            this.recordField = recordField;
            this.projectionMode = projectionMode;
        }
    }
}
