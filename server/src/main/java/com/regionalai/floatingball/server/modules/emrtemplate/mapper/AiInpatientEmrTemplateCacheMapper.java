package com.regionalai.floatingball.server.modules.emrtemplate.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.regionalai.floatingball.server.modules.emrtemplate.entity.AiInpatientEmrTemplateCache;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AiInpatientEmrTemplateCacheMapper extends BaseMapper<AiInpatientEmrTemplateCache> {

    // No row exists to lock on first registration. An update statement also clears
    // MyBatis's session cache so the second lookup sees the previous writer's commit.
    @Update("LOCK TABLE c_ai_inpatient_emr_tpl_cache IN SHARE ROW EXCLUSIVE MODE")
    void lockRegistration();
}
