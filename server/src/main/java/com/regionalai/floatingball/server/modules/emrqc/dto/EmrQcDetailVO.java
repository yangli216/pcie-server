package com.regionalai.floatingball.server.modules.emrqc.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class EmrQcDetailVO {

    private EmrQcRecordVO record;
    private String contentHash;
    private String htmlPreview = "";
    private List<EmrQcSectionVO> sections = new ArrayList<EmrQcSectionVO>();
    private EmrQcAnalysisVO qc;

    public boolean isCanAnalyze() {
        return sections != null && !sections.isEmpty();
    }

    public String getContentNotice() {
        return isCanAnalyze() ? null : "暂无可用的病历章节，仅供查看。请核对 PHIS 原文后重新查询。";
    }
}
