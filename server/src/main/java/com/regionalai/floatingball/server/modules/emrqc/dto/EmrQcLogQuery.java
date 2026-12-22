package com.regionalai.floatingball.server.modules.emrqc.dto;

import lombok.Data;

@Data
public class EmrQcLogQuery {
    private long current = 1;
    private long size = 10;
    private String dateFrom;
    private String dateTo;
    private Integer scoreMin;
    private Integer scoreMax;
    private String idOrg;
    private String hisOrgId;
    private String idRegion;
    private String patientName;
    private String qcStatus;
}
