package com.regionalai.floatingball.server.modules.emrtemplate.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.regionalai.floatingball.server.modules.emrtemplate.entity.AiOutpatientEmrTemplateSnapshot;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.util.List;

@Mapper
public interface AiOutpatientEmrTemplateSnapshotMapper extends BaseMapper<AiOutpatientEmrTemplateSnapshot> {
    @Select({"<script>SELECT s.id_snapshot FROM c_ai_outpatient_emr_tpl_snapshot s",
        "WHERE s.fg_active = '1' AND s.id_snapshot IN",
        "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
        "AND NOT EXISTS (SELECT 1 FROM c_ai_outpatient_emr_tpl_snapshot earlier",
        " WHERE earlier.id_org = s.id_org AND earlier.template_id = s.template_id AND earlier.fg_active = '1'",
        " AND (earlier.dt_last_received &lt; s.dt_last_received OR",
        " (earlier.dt_last_received = s.dt_last_received AND earlier.id_snapshot &lt; s.id_snapshot)))</script>"})
    List<String> baselineIds(@Param("ids") List<String> ids);

    @Select("SELECT id_org FROM c_ai_org WHERE id_org = #{org} FOR UPDATE")
    String lockRegistrationOrg(@Param("org") String org);

    // A pre-lock scope check may have cached the row before a concurrent edit committed.
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT id_snapshot FROM c_ai_outpatient_emr_tpl_snapshot WHERE id_snapshot = #{id} FOR UPDATE")
    String lockVersion(@Param("id") String id);
}
