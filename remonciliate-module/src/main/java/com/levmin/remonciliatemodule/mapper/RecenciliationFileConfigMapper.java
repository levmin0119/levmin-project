package com.levmin.remonciliatemodule.mapper;

import com.levmin.remonciliatemodule.entity.DcepBatchTaskCfgVO;
import com.levmin.remonciliatemodule.entity.RecenciliationFileConfig;
import com.levmin.remonciliatemodule.entity.TreadCountVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

@Mapper
public interface RecenciliationFileConfigMapper {

    DcepBatchTaskCfgVO getJobTask(@Param("jobName") String jobName);


    TreadCountVO selectByDynamicSqlCount(@Param("sql") String sql);


    List<Map<String, Object>>  selectByDynamicSql(@Param("sql")String sql);
}
