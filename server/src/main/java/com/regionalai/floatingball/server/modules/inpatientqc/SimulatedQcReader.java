package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.modules.inpatientqc.QcScoring.Check;
import com.regionalai.floatingball.server.modules.inpatientqc.QcScoring.Defect;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Admission;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Document;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

class SimulatedQcReader implements QcReader {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Override
    public List<Check> read(Request request) {
        List<Check> checks = new ArrayList<>();
        for (QcStandard.Item item : request.getItems()) {
            for (QcStandard.Clause clause : item.clauses) {
                if (clause.included) checks.add(check(request.getAdmission(), request.getTarget(), clause.key));
            }
        }
        return checks;
    }

    private Check check(Admission admission, Document doc, String key) {
        String id = doc.getId();
        String body = doc.getBody();
        if ("02.1".equals(key)) {
            if (doc.getTime() == null) return pending(id, key, "未提供完成时点，不能用修改时间判定超时。");
            LocalDateTime start = LocalDateTime.parse(admission.getAdmitted(), TIME);
            String times = "入院 " + admission.getAdmitted() + "，完成 " + doc.getTime();
            if (LocalDateTime.parse(doc.getTime(), TIME).isAfter(start.plusHours(24))) {
                return issue(id, key, "主诉", times, "核实文书完成时间。", Defect.ADMISSION_LATE, "admission");
            }
            return found(id, key, "主诉", times);
        }
        if ("节选".equals(doc.getState())) return pending(id, key, "仅有正文节选，缺项无法认定。");
        switch (key) {
            case "03.1": return found(id, key, "咳嗽3天，加重1天", "主要症状、时间和近况可见。");
            case "04.1": return found(id, key, "3天前在家受凉后缓慢起病", "起病经过有记录。");
            case "04.2": return found(id, key, "近1天加重，伴少量白痰", "有演变和伴随症状描述。");
            case "04.3":
                if (body.contains("服药后咳嗽无明显缓解")) {
                    return found(id, key, "服药后咳嗽无明显缓解", "入院前用药与疗效均已记录。");
                }
                return issue(id, key, "昨日在社区门诊口服止咳药",
                    "现病史记录了入院前服用止咳药，未说明服药后咳嗽是否缓解。",
                    "核对门诊用药经过，在现病史补充服药后的症状变化。", Defect.TREATMENT_EFFECT, "visit1");
            case "04.4": return found(id, key, "病后饮食、精神、睡眠及大小便如常", "一般情况已有描述。");
            case "04.5": return new Check(id, key, "未见适用依据", null, "未见其他需持续治疗的疾病线索。",
                null, null, null, 0, null);
            case "10.2":
            case "13.10":
                if (admission.document("A").getBody().contains("低钾血症") && ("A".equals(id) || "D2".equals(id))) {
                    return issue(id, key, "A".equals(id) ? "低钾血症" : "今日咳嗽减轻，继续原方案",
                        "A".equals(id) ? "入院记录补充了低钾血症，未见对应病程说明补充诊断的依据。"
                            : "本份病程记录了咳嗽变化，未说明补充低钾血症诊断的依据。",
                        "核实补充诊断的时间与依据，在对应病程中说明变更原因。", Defect.DIAGNOSIS_BASIS, "change1");
                }
                break;
            case "13.5":
                if (body.contains("接到危急值报告")) {
                    return issue(id, key, "14:00 接到危急值报告", "两份病程均未见处理经过，其他记录仍需复核。",
                        "核实是否有独立处理记录。", Defect.CRITICAL, "report1");
                }
                break;
            case "13.8":
                if (body.contains("补记昨日")) {
                    return issue(id, key, "补记昨日14:15结束的抢救记录", "补记时间为次日 10:30，需核对原始完成时点。",
                        "核实抢救记录是否在 6 小时内完成。", Defect.RESCUE, "rescue1");
                }
                break;
            case "15.1":
                if ("SIM-109".equals(admission.getAdmissionId())) {
                    return issue(id, key, "出院诊断", "出院记录列出了出院诊断，未明确入院诊断。",
                        "对照入院记录核实入院诊断，在出院记录中补充。", Defect.DISCHARGE_DETAIL, "discharge");
                }
                break;
            default: break;
        }
        return new Check(id, key, "未模拟", null, "本样例未模拟此项，不计分。", null, null, null, 0, null);
    }

    private Check pending(String id, String key, String reason) {
        return new Check(id, key, "待核实", null, reason, null, null, null, 0, null);
    }

    private Check found(String id, String key, String quote, String reason) {
        return new Check(id, key, "有记录", quote, reason, null, null, null, 0, null);
    }

    private Check issue(String id, String key, String quote, String reason, String advice, Defect defect, String event) {
        return new Check(id, key, "发现问题", quote, reason, advice, defect, event, 1, defect.veto() ? "high" : "medium");
    }
}
