package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Admission;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Document;
import lombok.Value;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Fixed ZJ-2021 rules shared by real and synthetic readers. Null rates always require review. */
final class QcScoring {
    enum Defect {
        TREATMENT_EFFECT(0.5, "缺治疗效果", "04.3"),
        DIAGNOSIS_BASIS(2, "补充诊断缺病程依据", "10.2", "13.10"),
        ADMISSION_LATE(5, "入院记录超过 24 小时", "02.1"),
        CRITICAL(null, "疑缺危急值处理记录", "13.5"),
        RESCUE(null, "疑抢救记录超时", "13.8"),
        DISCHARGE_DETAIL(null, "出院内容不全面", "15.1"),
        CHIEF_MISSING(1, "主诉遗漏主要症状或不能导出第一诊断", "03.1"),
        CHIEF_TIME(0.5, "主诉持续时间不准确", "03.1"),
        CHIEF_RECENT(0.5, "主诉缺近况", "03.1"),
        ONSET(0.5, "发病情况不清", "04.1"),
        EVOLUTION(0.5, "症状演变记录不全", "04.2"),
        PRIOR_CARE(0.5, "缺入院前检查或治疗经过", "04.3"),
        GENERAL(0.5, "缺一般情况", "04.4"),
        OTHER_DISEASE(0.5, "遗漏其他需治疗疾病", "04.5"),
        ORGAN_HISTORY(0.5, "缺重要脏器疾病史", "05.1"),
        ALLERGY(2, "缺食物或药物过敏史", "05.1"),
        PAST(0.5, "其他病史缺项", "05.2"),
        PERSONAL_MISSING(1, "缺个人史", "06.1"),
        MARRIAGE_MISSING(1, "缺婚育史或月经史", "06.2"),
        FAMILY_MISSING(1, "缺家族史或父母情况", "06.3"),
        HISTORY_FORMAT(0.5, "病史记录不规范", "06.1", "06.2", "06.3"),
        ASSESSMENT_MISSING(1, "缺专项评估", "07.1"),
        ASSESSMENT_FORMAT(0.5, "专项评估不规范", "07.1"),
        EXAM_CONFLICT(1, "一般查体与实际情况不符", "08.1"),
        EXAM_MISSING(0.5, "一般查体缺项", "08.1"),
        SPECIAL_EXAM(0.5, "专科检查不全或不准确", "08.2"),
        LYMPH(1, "缺有鉴别意义的区域淋巴结记录", "08.2"),
        AUXILIARY(0.5, "辅助检查或结果缺失或外院检查记录不规范", "09.1"),
        DIAGNOSIS_ERROR(null, "疑诊断错误", "10.1"),
        DIAGNOSIS_ORDER(1, "诊断不全面、不合理或排序有缺陷", "10.1"),
        ABBREVIATION(1, "诊断使用不通用简称", "10.1"),
        DIAGNOSIS_FORMAT(2, "修正或补充诊断不规范", "10.2"),
        FEATURES_MISSING(null, "疑未归纳病例特点或照抄现病史", "11.2"),
        FEATURES_BASIS(1, "病例特点依据不充分", "11.2"),
        DIFFERENTIAL_MISSING(1, "缺要求的鉴别诊断", "11.3"),
        DIFFERENTIAL_PARTIAL(0.5, "鉴别诊断不全面", "11.3"),
        PLAN(0.5, "诊疗计划不全或措施不具体", "11.4"),
        SERIOUS_CARE(null, "疑严重违反诊疗规范或用药原则", "13.1"),
        PLAN_DELAY(null, "诊疗过程或计划调整需酌情复核", "13.1"),
        COURSE_FORMAT(1, "病情或诊疗记录书写不规范", "13.1"),
        ORDER_CHANGE(2, "重要诊疗措施或医嘱变更无记录", "13.1"),
        COURSE_INTERVAL(2, "病程记录频次不足", "13.2"),
        CHANGE_RESPONSE(2, "病情变化或新发现缺处理记录", "13.2"),
        CRITICAL_DELAY(3, "危重病情记录不及时", "13.2"),
        NURSING_CONFLICT(2, "医护记录不一致", "13.2"),
        THERAPY_MISSING(5, "缺放化疗或康复治疗记录", "13.3"),
        THERAPY_FORMAT(null, "放化疗或康复记录需酌情复核", "13.3"),
        TEST_MISSING(2, "重要检查缺医嘱、报告或异常结果分析", "13.4"),
        TEST_FORMAT(null, "重要检查记录需酌情复核", "13.4"),
        CRITICAL_FORMAT(0.5, "危急值处理记录不规范", "13.5"),
        ANTIBIOTIC_SEVERE(null, "疑严重违反抗菌药物使用原则", "13.6"),
        ANTIBIOTIC_USE(null, "抗菌药物应用合理性需酌情复核", "13.6"),
        CULTURE(2, "抗菌药物使用前采样送培养不符合要求", "13.6"),
        ANTIBIOTIC_MISSING(2, "缺抗菌药物使用记录", "13.6"),
        ANTIBIOTIC_FORMAT(1, "抗菌药物使用记录不规范", "13.6"),
        ANTIBIOTIC_PERMISSION(3, "抗菌药物使用违反权限管理要求", "13.6"),
        HANDOVER_MISSING(5, "缺交接班、转科记录或阶段小结", "13.7"),
        HANDOVER_LATE(2, "接班或接科记录超时", "13.7"),
        RESCUE_CONFLICT(2, "抢救记录与抢救医嘱不一致", "13.8"),
        RESCUE_FORMAT(1, "抢救记录内容不规范", "13.8"),
        DISCHARGE_APPROVAL(1, "缺上级医师同意出院意见", "13.9"),
        INVASIVE_MISSING(5, "缺有创诊疗操作记录", "13.11"),
        INVASIVE_FORMAT(0.5, "有创操作记录不规范", "13.11"),
        INVASIVE_SIGNATURE(1, "缺操作医师签名", "13.11"),
        TRANSFUSION_ORDER(5, "缺输血前化验检查及输血医嘱", "13.12"),
        TRANSFUSION_OBSERVATION(1, "未按要求记录输血情况及不良反应", "13.12"),
        TRANSFUSION_EFFECT(1, "缺输血效果评价", "13.12"),
        TRANSFUSION_OTHER(null, "其他输血记录问题需酌情复核", "13.12"),
        DISCHARGE_ADVICE(1, "出院药物医嘱不具体或注意事项无针对性", "15.1");

        final Double rate;
        final String title;
        final List<String> clauses;

        Defect(Number rate, String title, String... clauses) {
            this.rate = rate == null ? null : rate.doubleValue();
            this.title = title;
            this.clauses = Arrays.asList(clauses);
        }

        boolean veto() {
            return this == CRITICAL || this == RESCUE || this == DIAGNOSIS_ERROR || this == FEATURES_MISSING
                || this == SERIOUS_CARE || this == ANTIBIOTIC_SEVERE;
        }
    }

    @Value
    @lombok.Builder
    @lombok.extern.jackson.Jacksonized
    static class Check {
        String documentId;
        String clause;
        String verdict;
        String evidence;
        String explanation;
        String advice;
        Defect defect;
        String event;
        int count;
        String severity; // Display priority only. Pre-upgrade checks have no severity.

        String itemId() {
            return clause.substring(0, clause.indexOf('.'));
        }
    }

    @Value
    @lombok.Builder
    @lombok.extern.jackson.Jacksonized
    static class Decision {
        String action;
        String reason;
        String actor;
        String time;
    }

    static class Issue {
        public String id, title;
        public boolean veto, discretionary, ignored, confirmed;
        public double deduction;
        public Decision decision;
        public List<Check> evidence = new ArrayList<>();
    }

    static class Project {
        public String id, title;
        public Integer points;
        public double deduction;
        public Double remaining;
        public boolean pending, untested;
    }

    /** No evidence is copied here. Detail links to the original checks by document ID. */
    static class DocumentScore {
        public String documentId;
        public int maxScore, pending, unresolved, untested;
        public Double score;
        public double deductions, timingDeduction;
        public boolean provisional, confirmedVeto;
        public List<Project> projects;
    }

    static class Result {
        public List<DocumentScore> documentScores;
        public List<Issue> issues = new ArrayList<>();
        public List<Project> projects = new ArrayList<>();
        public double deductions, vetoDeduction, timingDeduction;
        public int pending, unresolved, untested;
    }

    static Result calculate(QcStandard.Sheet sheet, Admission admission, List<Check> checks,
                            Map<String, Decision> decisions) {
        for (Check check : checks) {
            QcStandard.Item item = sheet.item(check.itemId());
            Document doc = admission.document(check.documentId);
            if (!doc.readable() || !item.scope.equals(doc.getType()) || item.clauses.stream().noneMatch(
                c -> c.included && c.key.equals(check.clause)) || (check.evidence != null &&
                (check.evidence.trim().isEmpty() || !doc.getBody().contains(check.evidence)))) {
                throw new BusinessException("试评条款或文书依据无效");
            }
        }
        boolean discharged = "已出院".equals(admission.getStage());
        Result result = aggregate(sheet, discharged, checks, decisions);
        result.documentScores = documentScores(sheet, discharged, checks, decisions);
        return result;
    }

    /** Reuse only checks validated at publication, including those in a verified pre-upgrade snapshot. */
    static List<DocumentScore> documentScores(QcStandard.Sheet sheet, boolean discharged,
                                               List<Check> checks, Map<String, Decision> decisions) {
        Map<String, List<Check>> byDocument = new LinkedHashMap<>();
        for (Check check : checks) {
            byDocument.computeIfAbsent(check.documentId, key -> new ArrayList<>()).add(check);
        }
        List<DocumentScore> scores = new ArrayList<>();
        byDocument.forEach((id, localChecks) -> {
            Result local = aggregate(sheet, discharged, localChecks, decisions);
            DocumentScore doc = new DocumentScore();
            doc.documentId = id;
            doc.projects = local.projects;
            for (Project project : local.projects) {
                if (project.points != null) doc.maxScore += project.points;
            }
            // A confirmed veto applies to the admission once, never to each source document.
            doc.confirmedVeto = local.vetoDeduction > 0;
            doc.deductions = local.deductions - local.vetoDeduction;
            doc.timingDeduction = local.timingDeduction;
            doc.pending = local.pending;
            doc.untested = local.untested;
            doc.unresolved = local.unresolved;
            boolean hasEvidence = localChecks.stream().anyMatch(check ->
                ("有记录".equals(check.verdict) || "发现问题".equals(check.verdict))
                    && sheet.item(check.itemId()).points != null);
            if (hasEvidence) doc.score = Math.max(0, doc.maxScore - doc.deductions);
            doc.provisional = doc.pending > 0 || doc.untested > 0 || doc.score == null;
            scores.add(doc);
        });
        return scores;
    }

    // The same event may occur in several documents. Deduplicate only within the requested scope.
    private static Result aggregate(QcStandard.Sheet sheet, boolean discharged, List<Check> checks,
                                    Map<String, Decision> decisions) {
        Result result = new Result();
        Map<String, Project> projects = new LinkedHashMap<>();
        Map<String, Issue> issues = new LinkedHashMap<>();
        for (Check check : checks) {
            QcStandard.Item item = sheet.item(check.itemId());
            Project project = projects.computeIfAbsent(item.id, id -> {
                Project p = new Project();
                p.id = id;
                p.title = item.title;
                p.points = item.points;
                return p;
            });
            if ("待核实".equals(check.verdict)) {
                project.pending = true;
                result.pending++;
            }
            Defect defect = check.defect;
            if ("未模拟".equals(check.verdict)) {
                project.untested = true;
                result.untested++;
            }
            if (defect == null) continue;
            if (!defect.clauses.contains(check.clause) || check.evidence == null || check.event == null
                || check.event.trim().isEmpty() || check.count < 1 || !"发现问题".equals(check.verdict)
                || (defect != Defect.TREATMENT_EFFECT && check.count != 1)) {
                throw new BusinessException("试评缺陷、证据或计次无效");
            }
            String id = defect.name() + "-" + check.event;
            Issue issue = issues.computeIfAbsent(id, key -> {
                Issue x = new Issue();
                x.id = key;
                x.title = defect.title;
                x.veto = defect.veto();
                x.discretionary = defect.rate == null && !x.veto;
                x.decision = decisions.get(key);
                x.ignored = x.decision != null && "ignore".equals(x.decision.action);
                x.confirmed = x.decision != null && "confirm".equals(x.decision.action);
                return x;
            });
            if (!issue.evidence.isEmpty() && issue.evidence.get(0).count != check.count) {
                throw new BusinessException("同一事件的计次存在冲突，请复核");
            }
            issue.evidence.add(check);
        }
        for (Issue issue : issues.values()) {
            result.issues.add(issue);
            if (issue.ignored) continue;
            result.unresolved++;
            Check first = issue.evidence.get(0);
            if (issue.veto || issue.discretionary) {
                if (issue.veto && issue.confirmed && discharged) {
                    result.vetoDeduction = 10;
                } else {
                    projects.get(first.itemId()).pending = true;
                    result.pending++;
                }
                continue;
            }
            issue.deduction = first.defect.rate * first.count;
            Project project = projects.get(first.itemId());
            project.deduction += issue.deduction;
            if (project.points == null) result.timingDeduction += issue.deduction;
            result.deductions += issue.deduction;
        }
        result.deductions += result.vetoDeduction;
        for (Project project : projects.values()) {
            if (project.points != null && project.deduction > project.points) {
                project.pending = true;
                result.pending++;
            }
            if (project.points != null && !project.pending && !project.untested) project.remaining = project.points - project.deduction;
            result.projects.add(project);
        }
        return result;
    }
}
