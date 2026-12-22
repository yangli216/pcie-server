package com.regionalai.floatingball.server.modules.emrqc.dto;

import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
public class EmrQcLogRecordVO extends EmrQcRecordVO {
    private String idQcRecord;
    private String idOrg;
    private String hisOrgId;
    private String orgName;
    private String idRegion;
    private String regionName;
}
