package com.levmin.remonciliatemodule;

import com.alibaba.fastjson.JSON;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.levmin.remonciliatemodule.entity.DcepBatchTaskCfgVO;
import com.levmin.remonciliatemodule.entity.RecenciliationFileConfig;
import com.levmin.remonciliatemodule.mapper.RecenciliationFileConfigMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;

@SpringBootTest
class RemonciliateModuleApplicationTests {

    @Autowired
    private RecenciliationFileConfigMapper recenciliationFileConfigMapper;
    @Test
    void contextLoads() {

    }

    @Test
    public void test01(){
        DcepBatchTaskCfgVO nudrufrpibssucctxn = recenciliationFileConfigMapper.getJobTask("NUDRUFRPIBSSUCCTXN");
        System.out.println(JSON.toJSON(nudrufrpibssucctxn));
    }


    @Autowired
    private DataSource dataSource;

    @Test
    public void testJdbcConnection() throws Exception {
        HikariDataSource hikari = (HikariDataSource) dataSource;

        System.out.println("JDBC URL：" + hikari.getJdbcUrl());
        System.out.println("Driver：" + hikari.getDriverClassName());
        System.out.println("连接超时：" + hikari.getConnectionTimeout());

        try (var connection = dataSource.getConnection()) {
            System.out.println("数据库连接成功！");
        }
    }
}
