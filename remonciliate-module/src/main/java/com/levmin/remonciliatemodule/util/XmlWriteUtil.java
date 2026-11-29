package com.levmin.remonciliatemodule.util;


import com.levmin.remonciliatemodule.entity.RecenciliationFileConfig;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.List;

public class XmlWriteUtil implements AutoCloseable {

    /**
     * 使用 64KB 缓冲区，减少磁盘写入次数
     */
    private static final int BUFFER_SIZE = 64 * 1024;

    private final BufferedWriter writer;

    /**
     * 提前拆分模板，避免每次分页写入时重复处理
     */
    private final String pageHeader;

    private final String pageFooter;

    private final String fileTailInfo;

    private boolean closed = false;

    /**
     * 初始化文件流，并写入文件头
     */
    public XmlWriteUtil(RecenciliationFileConfig config,
                        String rowNum,
                        String pageNum,
                        String sumTxAmt) throws IOException {

        // 提前处理分页模板，避免每页重复拆分
        String fileBody = config.getFileBody();

        int index = fileBody.indexOf("${RECORD_LIST}");

        this.pageHeader = fileBody.substring(0, index);
        this.pageFooter = fileBody.substring(
                index + "${RECORD_LIST}".length()
        );

        this.fileTailInfo = config.getFileTailInfo();

        String filePath = config.getFilePath() + config.getFileName();
        Path path = Paths.get(filePath);

        // 创建文件写入流
        BufferedWriter bufferedWriter = new BufferedWriter(
                new OutputStreamWriter(
                        Files.newOutputStream(
                                path,
                                StandardOpenOption.CREATE,
                                StandardOpenOption.TRUNCATE_EXISTING,
                                StandardOpenOption.WRITE
                        ),
                        StandardCharsets.UTF_8
                ),
                BUFFER_SIZE
        );

        try {
            // 写入文件头
            String fileHeader = config.getFileHeaderInfo()
                    .replace("$ROWNUM", rowNum)
                    .replace("$PAGENUM", pageNum)
                    .replace("$SUMTXAMT", sumTxAmt);

            bufferedWriter.write(fileHeader);

        } catch (IOException | RuntimeException e) {
            // 构造过程中发生异常，也要关闭文件流
            try {
                bufferedWriter.close();
            } catch (IOException closeException) {
                e.addSuppressed(closeException);
            }

            throw e;
        }

        this.writer = bufferedWriter;
    }

    /**
     * 写入一页交易信息
     *
     * @param xmlFragmentList 交易记录
     * @param num             当前页码
     */
    public void writeXmlTradeInfo(List<String> xmlFragmentList, int num)
            throws IOException {

        checkOpen();

        String pageNo = String.valueOf(num);
        String recordNum = String.valueOf(xmlFragmentList.size());

        // 写入分页头
        String header = pageHeader
                .replace("${PAYNO}", pageNo)
                .replace("${RECORDNUM}", recordNum);

        writer.write(header);

        // 逐条写入交易记录，不额外创建集合
        for (String tradeInfo : xmlFragmentList) {
            writer.write(tradeInfo);
            writer.newLine();
        }

        // 写入分页尾
        writer.write(pageFooter);
    }

    /**
     * 写入文件尾
     */
    public void writeXmlTailInfo() throws IOException {

        checkOpen();

        writer.newLine();
        writer.write(fileTailInfo);
    }

    /**
     * 检查文件流状态
     */
    private void checkOpen() throws IOException {
        if (closed) {
            throw new IOException("文件写入流已经关闭");
        }
    }

    /**
     * 关闭文件流
     */
    @Override
    public void close() throws IOException {

        if (!closed) {
            closed = true;
            writer.close();
        }
    }
}
