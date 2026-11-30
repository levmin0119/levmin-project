package com.levmin.remonciliatemodule.controller;

import com.alibaba.fastjson.JSON;
import com.levmin.remonciliatemodule.entity.DcepBatchTaskCfgVO;
import com.levmin.remonciliatemodule.entity.RecenciliationFileConfig;
import com.levmin.remonciliatemodule.mapper.RecenciliationFileConfigMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/test")
public class TestController {

    @Autowired
    RecenciliationFileConfigMapper recenciliationFileConfigMapper;

    @GetMapping("/selectTask")
    public void test(){
        DcepBatchTaskCfgVO nudrufrpibssucctxn = recenciliationFileConfigMapper.getJobTask("NUDRUFRPIBSSUCCTXN");
        System.out.println(JSON.toJSON(nudrufrpibssucctxn));
    }
}
