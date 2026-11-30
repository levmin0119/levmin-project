package com.levmin.remonciliatemodule.entity;


import lombok.Data;

@Data
public class DcepBatchTaskCfgVO {

    /**
     * xxlJob批量任务名称
     */
    private String	TASKNAME;

    /**
     * xxlJob批量任务名称中文描述
     */
    private String	BATCHTASKNAME;

    /**
     * 文件生成流水查询sql
     */
    private String	MTGSQLCNTT;

    /**
     * 数据校验SQL内容
     */
    private String	SQLSENTENCECONTENT;

    /**
     * 批量任务生成对账文件名称
     */
    private String	CHECKACCFILENAME;

    /**
     * 文件生成路径
     */
    private String	FILEPATH;

    /**
     * 批量任务xml文件头部信息
     */
    private String	FILEHEADERINFO;

    /**
     * 批量任务xml文件尾部信息
     */
    private String	FILETAILINFO;

    /**
     * 批量任务xml文件体标签信息
     */
    private String	FILECONTENT;

    /**
     * 批量任务文件增全量标识 A: 增量, I全量
     */
    private String	RISETQFLAGCD;

    /**
     * 数据库名称
     */
    private String	SRCTBDBNAME;

    /**
     * 文件拆分大小
     */
    private String	SPLITFILENUM;
}
