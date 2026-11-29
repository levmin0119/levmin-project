package com.levmin.remonciliatemodule.mapper;

import com.levmin.remonciliatemodule.entity.RecenciliationFileConfig;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface RecenciliationFileConfigMapper {

    RecenciliationFileConfig getJobTask(@Param("jobName") String jobName);

}
