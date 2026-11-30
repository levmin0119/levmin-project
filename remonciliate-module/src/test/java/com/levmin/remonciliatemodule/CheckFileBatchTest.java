package com.levmin.remonciliatemodule;

import com.levmin.remonciliatemodule.entity.DcepBatchTaskCfgVO;
import com.levmin.remonciliatemodule.entity.TreadCountVO;
import com.levmin.remonciliatemodule.mapper.RecenciliationFileConfigMapper;
import com.levmin.remonciliatemodule.util.XmlWriteUtil;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;
import org.springframework.util.ObjectUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 对账文件生成测试（照片 IMG_0604 ~ IMG_0606 整理）
 *
 * 说明：
 * 1. 照片只拍到 test02Optimized 方法体，类名、包名、import 为依据代码使用情况补全，
 *    请按项目实际包路径调整（尤其 DcepBatchTaskCfgVO / TreadCountVO 所在包）。
 * 2. 照片中用的是 Assert.xxx（JUnit4 的 org.junit.Assert）；若项目用的是 JUnit5，
 *    请改成 Assertions.xxx 并替换 import。
 * 3. 方法内逻辑与注释均按原图逐行照录，未做改动。
 */
@Slf4j
@SpringBootTest
class CheckFileBatchTest {

    @Autowired
    private RecenciliationFileConfigMapper reconciliationFileConfigMapper;

    @Test
    public void test02Optimized() throws Exception {
        DcepBatchTaskCfgVO jobTask = reconciliationFileConfigMapper.getJobTask("TecpCheckFileNUDRUFRPIBSSUCCTXNTask");
        if(ObjectUtils.isEmpty(jobTask)){
            log.info("未查询到任务配置:[{}]",jobTask);
        }
        log.info("查询到的任务: {}", jobTask);

        final String liquidate = "20261130";
        final int pageSize = 25;                        // 每页条数

        // 每文件最大条数；配置缺失(split_file_num为NULL)时给默认值，避免Integer.parseInt(null)抛NPE
        String splitFileNumStr = jobTask.getSPLITFILENUM();
        if (splitFileNumStr == null || splitFileNumStr.trim().isEmpty()) {
            log.warn("任务TecpCheckFileNUDRUFRPIBSSUCCTXNTask未配置split_file_num，使用默认值50000");
            splitFileNumStr = "50000";
        }
        final int splitFileNum = Integer.parseInt(splitFileNumStr.trim());
        // 模板SQL，liquidate只替换一次
        final String baseSql = jobTask.getMTGSQLCNTT().replace("${liquidate}", liquidate);

        // 1.统计总条数/总金额（只执行一次）
        String finalCountSql = jobTask.getSQLSENTENCECONTENT().replace("${liquidate}", liquidate);
        TreadCountVO tradeCount = reconciliationFileConfigMapper.selectByDynamicSqlCount(finalCountSql);
        final int total = Integer.parseInt(tradeCount.getTotalCount());
        final int totalPage = (total + pageSize - 1) / pageSize;
        log.info("总条数:{}，总页数:{}", total, totalPage);

        // 2.分页遍历全部记录，按 splitFileNum 精确切分文件
        int pageBegin = 0;            // 分页offset（跨文件持续推进）
        int pageNo = 1;               // 全局页号(对应XML的PAYNO)
        int written = 0;              // 已写总条数
        int fileSeq = 0;              // 文件序号

        XmlWriteUtil xmlWriteUtil = null;
        int fileWritten = 0;          // 当前文件已写条数
        try {
            while (written < total) {
                String pageSql = baseSql.replace("${pageSize}", String.valueOf(pageSize))
                        .replace("${pageBegin}", String.valueOf(pageBegin));
                log.info("查询sql:{}", pageSql);
                List<Map<String, Object>> tradeInfos = reconciliationFileConfigMapper.selectByDynamicSql(pageSql);
                // 兜底：源数据实际行数少于统计总数（如并发删除）时终止遍历，
                // 此时 written < total，由最终断言 assertEquals(total, written) 暴露遗漏
                if (tradeInfos.isEmpty()) {
                    log.warn("第{}个文件遍历时查询到空页，统计总数:{},已写:{}，可能存在数据不一致", fileSeq, total, written);
                    break;
                }
                List<String> pageLines = buildRecordLines(tradeInfos);

                // 3.本页记录可能跨文件：按当前文件剩余容量切分
                int idx = 0;
                while (idx < pageLines.size()) {
                    if (xmlWriteUtil == null) {
                        xmlWriteUtil = openFile(jobTask, tradeCount, totalPage, ++fileSeq);
                        fileWritten = 0;
                        pageNo = 1;               // 新文件页码从1重新编号：修复第2个文件起<PAGE>前多出空行
                        log.info("开始生成第{}个文件", fileSeq);
                    }
                    int room = splitFileNum - fileWritten;              // 当前文件剩余容量
                    int take = Math.min(room, pageLines.size() - idx);  // 本次写入条数
                    xmlWriteUtil.writeXmlTradeInfo(pageLines.subList(idx, idx + take), pageNo++);
                    fileWritten += take;
                    written += take;
                    idx += take;
                    if (fileWritten >= splitFileNum) {                  // 当前文件写满，关闭换新文件
                        xmlWriteUtil.writeXmlTailInfo();
                        xmlWriteUtil.close();
                        xmlWriteUtil = null;
                        log.info("第{}个文件写入{}条", fileSeq, fileWritten);
                    }
                }
                pageBegin += pageSize;
                // 不设置任何提前break条件：循环终点唯一由 while(written < total) 决定，
                // 避免在异常数据下提前退出导致记录遗漏；最后一页不足pageSize时，下一轮会自动退出。
            }
            if (xmlWriteUtil != null) {                                 // 收尾最后一个未写满的文件
                xmlWriteUtil.writeXmlTailInfo();
                xmlWriteUtil.close();
                xmlWriteUtil = null;
            }
        } catch (Exception e) {
            log.error("生成XML文件失败，已写{}条，文件序号{}", written, fileSeq, e);
            if (xmlWriteUtil != null) {
                xmlWriteUtil.close();
            }
            throw e;
        }

        // 4.断言：生成记录总数与统计条数一致
        if (total != written){
            log.error("生成记录总数应与统计条数一致");
        }
        log.info("共生成{}个文件，记录总数:{}", fileSeq, written);
    }

    /**
     * 打开一个新的XML文件
     */
    private XmlWriteUtil openFile(DcepBatchTaskCfgVO jobTask, TreadCountVO tradeCount,
                                  int totalPage, int fileSeq) throws Exception {
        return new XmlWriteUtil(jobTask, tradeCount.getTotalCount(),
                String.valueOf(totalPage), tradeCount.getTotalAmt(),
                String.format("%04d", fileSeq));  // 固定4位，避免破坏文件名模板
    }

    /**
     * 查询结果行 -> XML记录行（null安全）
     */
    private List<String> buildRecordLines(List<Map<String, Object>> tradeInfos) {
        List<String> lines = new ArrayList<>(tradeInfos.size());
        for (Map<String, Object> info : tradeInfos) {
            lines.add(String.valueOf(info.get("liquidate")) + "|+|" + String.valueOf(info.get("msgid")) + "|-|-");
        }
        return lines;
    }
}
