package com.levmin.remonciliatemodule.entity;

import lombok.Data;

@Data
public class RecenciliationFileConfig {


    private String jobName;
    private String jobDesc;
    private String sqlSentence;
    private String filePath;
    private String fileName;
    private String fileHeaderInfo;
    private String fileTailInfo;
    private String fileBody;
//    private String sqlSentenceCount;
}
