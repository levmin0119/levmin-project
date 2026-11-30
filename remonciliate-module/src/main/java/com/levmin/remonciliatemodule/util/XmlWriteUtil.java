package com.levmin.remonciliatemodule.util;

import com.levmin.remonciliatemodule.entity.DcepBatchTaskCfgVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DCEP 批量任务 XML 文件写工具（按「一个文件 = 文件头 + N 个分页 + 文件尾」拼装）。
 *
 * <p>调用方用法（CheckFileBatchTest 现有写法，无需改动）：</p>
 * <pre>
 * XmlWriteUtil util = new XmlWriteUtil(jobTask, totalCount, String.valueOf(totalPage), totalAmt, "0001");
 * util.writeXmlTradeInfo(lines, pageNo);
 * util.writeXmlTailInfo();
 * util.close();
 * </pre>
 *
 * <p>与 DCEP_BATCH_TASK_CFG 表里真实模板的对应关系（占位符均<strong>不带花括号</strong>，
 * 同时兼容 ${XXX} 写法）：</p>
 * <ul>
 *   <li>FILE_HEADER_INFO：$ROWNUM / $PAGENUM / $SUMTXAMT，以 DATABODY 开始标签结尾</li>
 *   <li>FILE_CONTENT：PAGE 标签（PAGENO=$PAYNO、RECORDNUM=$RECORDNUM）+ 换行 + $RECORD_LIST + PAGE 结束标签</li>
 *   <li>FILE_TAIL_INFO：DATABODY 结束标签 + DATAFILE 结束标签 + 换行</li>
 *   <li>CHECK_ACC_FILE_NAME：{@code ..._%s_A_%s_0002.xml}，占位符个数可与实参个数不一致</li>
 * </ul>
 *
 * <p>几个关键行为：</p>
 * <ol>
 *   <li>模板里的 CRLF 统一成 LF，分页之间、分页与文件尾之间不会多出空行；</li>
 *   <li>先写临时文件，正常写完文件尾后才原子替换成正式文件；中途失败（未写文件尾）则丢弃临时文件，
 *       避免下游读到半截 XML；</li>
 *   <li>编码取自 XML 声明的 {@code encoding="GB2312"}，遇到该编码无法表示的字直接抛错并指出具体字符，
 *       不会静默写成 '?' 污染对账数据；</li>
 *   <li>配置里的 FILE_PATH 在本机不可用时（如 {@code /media/psbc/...}），
 *       可用 {@code -Ddcep.xml.outputDir=/你/可写/目录} 临时改写到别处。</li>
 * </ol>
 */
public class XmlWriteUtil implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(XmlWriteUtil.class);

    /**
     * 输出目录覆盖开关，便于本机/无权限环境临时改写到可写目录
     */
    public static final String OUTPUT_DIR_PROPERTY = "dcep.xml.outputDir";

    /**
     * 64KB 缓冲区，减少磁盘写入次数
     */
    private static final int BUFFER_SIZE = 64 * 1024;

    /**
     * XML 声明里识别不到编码时的兜底（GB2312 的超集，能写更多汉字）
     */
    private static final Charset DEFAULT_CHARSET = Charset.forName("GBK");

    private static final String LINE_SEPARATOR = "\n";

    private static final Pattern XML_ENCODING_PATTERN =
            Pattern.compile("encoding\\s*=\\s*[\"']([^\"']+)[\"']");

    /**
     * printf 风格占位符（%s / %d / %04d / %1$s 等）
     */
    private static final Pattern FORMAT_PLACEHOLDER_PATTERN =
            Pattern.compile("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[sSdD]");

    /**
     * %% 的临时替换标记，避免被当成格式符
     */
    private static final String PERCENT_ESCAPE = "\u0000PCT\u0000";

    private static final String KEY_ROW_NUM = "ROWNUM";
    private static final String KEY_PAGE_NUM = "PAGENUM";
    private static final String KEY_SUM_TX_AMT = "SUMTXAMT";
    private static final String KEY_PAY_NO = "PAYNO";
    private static final String KEY_RECORD_NUM = "RECORDNUM";
    private static final String KEY_RECORD_LIST = "RECORD_LIST";

    private final Writer writer;

    private final Charset charset;

    /**
     * 只用于校验「字符能否被目标编码表示」，不参与实际写出
     */
    private final CharsetEncoder encoder;

    /**
     * 分页模板中 {@code $RECORD_LIST} 之前的部分（含 $PAYNO / $RECORDNUM，逐页替换）
     */
    private final String pageHeader;

    /**
     * 分页模板中 {@code $RECORD_LIST} 之后的部分（通常是 {@code </PAGE>}）
     */
    private final String pageFooter;

    /**
     * 分页模板自身是否已带结尾换行，避免重复补换行导致空行
     */
    private final boolean pageFooterHasNewline;

    private final String fileTailInfo;

    private final boolean tailHasNewline;

    private final String taskName;

    /**
     * 正式输出文件
     */
    private final Path targetPath;

    /**
     * 正在写的临时文件，写完文件尾后才替换成正式文件
     */
    private final Path tempPath;

    private int pageCount = 0;
    private int recordCount = 0;
    private boolean tailWritten = false;
    private boolean closed = false;

    /**
     * 初始化文件流并写入文件头。
     *
     * @param config   批量任务配置（对应 DCEP_BATCH_TASK_CFG 一行）
     * @param rowNum   文件头里的 {@code $ROWNUM}（调用方传统计总条数）
     * @param pageNum  文件头里的 {@code $PAGENUM}（调用方传总页数）
     * @param sumTxAmt 文件头里的 {@code $SUMTXAMT}（调用方传总金额）
     * @param fileSeq  文件序号，用于填充文件名模板里的 %s（调用方已格式化成 %04d）
     * @throws IOException 模板缺失、编码不支持、目录不可写等
     */
    public XmlWriteUtil(DcepBatchTaskCfgVO config,
                        String rowNum,
                        String pageNum,
                        String sumTxAmt,
                        String fileSeq) throws IOException {

        if (config == null) {
            throw new IllegalArgumentException("批量任务配置不能为空");
        }
        this.taskName = isBlank(config.getTASKNAME()) ? "<未知任务>" : config.getTASKNAME();

        // ---------- 1. 文件头：替换 $ROWNUM / $PAGENUM / $SUMTXAMT ----------
        String headerTemplate = config.getFILEHEADERINFO();
        if (isBlank(headerTemplate)) {
            throw new IllegalArgumentException("任务[" + taskName + "]未配置 FILE_HEADER_INFO，无法生成XML文件头");
        }
        String fileHeader = normalizeLineEndings(headerTemplate);
        fileHeader = replacePlaceholder(fileHeader, KEY_ROW_NUM, rowNum);
        fileHeader = replacePlaceholder(fileHeader, KEY_PAGE_NUM, pageNum);
        fileHeader = replacePlaceholder(fileHeader, KEY_SUM_TX_AMT, sumTxAmt);
        fileHeader = endsWithLineSeparator(fileHeader) ? fileHeader : fileHeader + LINE_SEPARATOR;
        // 文件头若没替换干净（模板里漏配了某个占位符），至少留个痕迹，别把字面量写进对账文件
        warnIfPlaceholderLeft(fileHeader, "FILE_HEADER_INFO");

        // ---------- 2. 分页模板：按 $RECORD_LIST 切成前后两段，逐页填 $PAYNO / $RECORDNUM ----------
        String fileContent = config.getFILECONTENT();
        if (isBlank(fileContent)) {
            throw new IllegalArgumentException("任务[" + taskName + "]未配置 FILE_CONTENT，无法生成分页标签");
        }
        String pageTemplate = normalizeLineEndings(fileContent);
        int listIndex = indexOfPlaceholder(pageTemplate, KEY_RECORD_LIST);
        if (listIndex < 0) {
            throw new IllegalArgumentException(
                    "任务[" + taskName + "]的 FILE_CONTENT 中缺少 $RECORD_LIST 占位符，无法知道记录写在哪里");
        }
        int listLength = placeholderLengthAt(pageTemplate, listIndex, KEY_RECORD_LIST);
        // 重复配置的 $RECORD_LIST 全部抹掉，避免字面量漏到文件里
        this.pageHeader = stripPlaceholder(pageTemplate.substring(0, listIndex), KEY_RECORD_LIST);
        this.pageFooter = stripPlaceholder(pageTemplate.substring(listIndex + listLength), KEY_RECORD_LIST);
        this.pageFooterHasNewline = endsWithLineSeparator(pageFooter);
        warnIfPlaceholderLeft(pageHeader, "FILE_CONTENT($RECORD_LIST 之前)");
        warnIfPlaceholderLeft(pageFooter, "FILE_CONTENT($RECORD_LIST 之后)");

        // ---------- 3. 文件尾 ----------
        String tail = config.getFILETAILINFO();
        if (tail == null) {
            throw new IllegalArgumentException("任务[" + taskName + "]未配置 FILE_TAIL_INFO，无法收尾XML文件");
        }
        this.fileTailInfo = normalizeLineEndings(tail);
        this.tailHasNewline = fileTailInfo.isEmpty() || endsWithLineSeparator(fileTailInfo);

        // ---------- 4. 编码：以 XML 声明为准，并提前校验模板能被该编码表示 ----------
        this.charset = resolveCharset(headerTemplate);
        this.encoder = charset.newEncoder();
        requireEncodable(fileHeader, "FILE_HEADER_INFO");
        requireEncodable(fileTailInfo, "FILE_TAIL_INFO");

        // ---------- 5. 目标路径：路径 + 文件名（文件名模板用文件序号填充） ----------
        String fileName = resolveFileName(config.getCHECKACCFILENAME(), fileSeq, taskName);
        Path dir = resolveOutputDir(config.getFILEPATH());
        this.targetPath = dir.resolve(fileName);
        this.tempPath = dir.resolve(fileName + ".part" + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
        requireEncodable(targetPath.getFileName().toString(), "CHECK_ACC_FILE_NAME");

        // ---------- 6. 建流写文件头；任何一步失败都不留临时文件 ----------
        Writer bufferedWriter = null;
        try {
            bufferedWriter = new BufferedWriter(
                    new OutputStreamWriter(
                            Files.newOutputStream(tempPath,
                                    StandardOpenOption.CREATE_NEW,
                                    StandardOpenOption.WRITE),
                            charset),
                    BUFFER_SIZE);
            bufferedWriter.write(fileHeader);
            bufferedWriter.flush();
        } catch (IOException | RuntimeException e) {
            closeQuietly(bufferedWriter);
            deleteQuietly(tempPath);
            throw e;
        }
        this.writer = bufferedWriter;
    }

    /**
     * 写入一页交易信息。
     *
     * @param xmlFragmentList 交易记录（每行一条，null 元素按空行处理）
     * @param num             当前页码，对应 XML 的 PAYNO
     */
    public void writeXmlTradeInfo(List<String> xmlFragmentList, int num) throws IOException {

        ensureStateForWrite();

        // 空页不落 &lt;PAGE&gt; 标签，避免生成 "&lt;PAGE ...&gt;&lt;/PAGE&gt;" 这种空分页
        if (xmlFragmentList == null || xmlFragmentList.isEmpty()) {
            log.warn("任务[{}]第{}页没有记录，跳过空分页", taskName, num);
            return;
        }
        if (num <= 0) {
            throw new IllegalArgumentException("任务[" + taskName + "]页码必须是正整数，当前值: " + num);
        }

        String header = replacePlaceholder(pageHeader, KEY_PAY_NO, String.valueOf(num));
        header = replacePlaceholder(header, KEY_RECORD_NUM, String.valueOf(xmlFragmentList.size()));

        writer.write(header);
        for (String tradeInfo : xmlFragmentList) {
            if (tradeInfo != null) {
                // 一条记录必须是一行，值里的换行会把 XML 结构拆断
                String line = normalizeLineEndings(tradeInfo);
                requireEncodable(line, "第" + num + "页记录(第" + (recordCount + 1) + "条)");
                writer.write(line);
            }
            writer.write(LINE_SEPARATOR);
        }
        writer.write(pageFooter);
        if (!pageFooterHasNewline) {
            writer.write(LINE_SEPARATOR);
        }

        pageCount++;
        recordCount += xmlFragmentList.size();
    }

    /**
     * 写入文件尾。幂等，调用后仍需 close()。
     */
    public void writeXmlTailInfo() throws IOException {

        ensureStateForWrite();
        if (tailWritten) {
            log.warn("任务[{}]文件尾已写过，忽略重复调用: {}", taskName, targetPath.getFileName());
            return;
        }

        writer.write(fileTailInfo);
        if (!tailHasNewline) {
            writer.write(LINE_SEPARATOR);
        }
        writer.flush();
        tailWritten = true;
    }

    /**
     * 本次写入的文件路径（正式文件，不是临时文件）
     */
    public String getFilePath() {
        return targetPath.toString();
    }

    /**
     * 已写分页数
     */
    public int getPageCount() {
        return pageCount;
    }

    /**
     * 已写记录数
     */
    public int getRecordCount() {
        return recordCount;
    }

    /**
     * 文件流是否已关闭
     */
    public boolean isClosed() {
        return closed;
    }

    /**
     * 关闭文件流：只有写全了文件尾才把临时文件转正，否则丢弃，避免半截文件被下游读走。
     * 重复调用安全。
     */
    @Override
    public void close() throws IOException {

        if (closed) {
            return;
        }
        closed = true;

        IOException closeError = null;
        try {
            writer.close();
        } catch (IOException e) {
            closeError = e;
        }

        if (closeError != null) {
            deleteQuietly(tempPath);
            throw closeError;
        }

        if (!tailWritten) {
            // 调用方异常退出（没写文件尾）：丢弃半截文件，只保留日志
            deleteQuietly(tempPath);
            log.error("任务[{}]未写文件尾即关闭，已丢弃未完成的临时文件（分页{}个，记录{}条），目标文件未生成: {}",
                    taskName, pageCount, recordCount, targetPath);
            return;
        }

        moveToTarget();
        log.info("任务[{}]文件落盘完成: {}（分页{}个，记录{}条）",
                taskName, targetPath, pageCount, recordCount);
    }

    // ------------------------------------------------------------------
    // 内部工具方法
    // ------------------------------------------------------------------

    private void moveToTarget() throws IOException {
        try {
            Files.move(tempPath, targetPath,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicFailed) {
            // 某些文件系统（如部分网络盘）不支持原子移动，退化成普通替换
            log.warn("任务[{}]原子替换失败，改用普通替换: {}", taskName, atomicFailed.getMessage());
            try {
                Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                deleteQuietly(tempPath);
                throw new IOException("任务[" + taskName + "]文件转正失败: " + targetPath, e);
            }
        }
    }

    private void ensureStateForWrite() throws IOException {
        if (closed) {
            throw new IOException("文件写入流已经关闭: " + targetPath);
        }
        if (tailWritten) {
            throw new IOException("任务[" + taskName + "]已写文件尾，不能再写分页: " + targetPath);
        }
    }

    /**
     * 解析输出目录：优先 -Ddcep.xml.outputDir，其次配置的 FILE_PATH。
     */
    private Path resolveOutputDir(String configuredPath) throws IOException {

        String override = System.getProperty(OUTPUT_DIR_PROPERTY);
        String pathText = isBlank(override) ? configuredPath : override;
        if (isBlank(pathText)) {
            throw new IllegalArgumentException("任务[" + taskName + "]未配置 FILE_PATH，无法确定输出目录");
        }

        Path dir = Paths.get(pathText.trim());
        try {
            Files.createDirectories(dir);
        } catch (IOException | RuntimeException e) {
            throw new IOException("任务[" + taskName + "]输出目录不可用: " + dir
                    + "（配置 FILE_PATH=" + configuredPath + "）"
                    + "；本机无权限时可用 -D" + OUTPUT_DIR_PROPERTY + "=/可写目录 临时改写", e);
        }
        if (!isBlank(override)) {
            log.warn("任务[{}]输出目录被 -D{} 改写为: {}（原配置: {}）", taskName, OUTPUT_DIR_PROPERTY, dir, configuredPath);
        }
        return dir.toAbsolutePath();
    }

    /**
     * 按文件名模板生成文件名。
     *
     * <p>模板形如 {@code 99100140000_XXX_0000_%s_A_%s_0002.xml}：占位符个数和调用方参数个数
     * 不一致（这里固定 2 个 %s 只传 1 个值），所以不用 {@link String#format}，
     * 而是把每个占位符都替换成文件序号，同时支持 %s / %d / %04d / %1$s 与 %% 转义。</p>
     */
    private static String resolveFileName(String template, String fileSeq, String taskName) {

        if (isBlank(template)) {
            throw new IllegalArgumentException("任务[" + taskName + "]未配置 CHECK_ACC_FILE_NAME，无法确定文件名");
        }
        if (isBlank(fileSeq)) {
            throw new IllegalArgumentException("任务[" + taskName + "]生成文件名时文件序号为空");
        }

        String work = template.trim().replace("%%", PERCENT_ESCAPE);
        Matcher matcher = FORMAT_PLACEHOLDER_PATTERN.matcher(work);
        StringBuilder fileName = new StringBuilder(work.length());
        int lastEnd = 0;
        while (matcher.find()) {
            fileName.append(work, lastEnd, matcher.start()).append(fileSeq);
            lastEnd = matcher.end();
        }
        fileName.append(work.substring(lastEnd));
        return fileName.toString().replace(PERCENT_ESCAPE, "%");
    }

    /**
     * 校验字符串能被目标编码表示，不能则抛出指明位置与字符的错误，绝不静默替换成 '?'。
     */
    private void requireEncodable(String text, String where) throws IOException {
        if (text == null || text.isEmpty() || encoder.canEncode(text)) {
            return;
        }
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            String single = new String(Character.toChars(codePoint));
            if (!encoder.canEncode(single)) {
                throw new IOException("任务[" + taskName + "]的" + where + "中有字符无法用编码[" + charset.name()
                        + "]表示: '" + single + "'(U+" + Integer.toHexString(codePoint).toUpperCase() + ")，"
                        + "位置 " + i + "，内容片段: " + snippet(text, i));
            }
            i += Character.charCount(codePoint);
        }
    }

    /**
     * 模板里若残留未替换的占位符（配置写错），只告警不中断，避免把 {$XXX} 之类写进对账文件还没人发现
     */
    private void warnIfPlaceholderLeft(String text, String where) {
        if (text != null && text.indexOf("${") >= 0) {
            log.warn("任务[{}]的{}中仍存在未识别的占位符: {}", taskName, where, snippet(text, text.indexOf("${")));
        }
    }

    private static String snippet(String text, int index) {
        int from = Math.max(0, index - 20);
        int to = Math.min(text.length(), index + 40);
        return "..." + text.substring(from, to).replace("\n", "\\n") + "...";
    }

    /**
     * 找占位符位置，兼容 $XXX 与 ${XXX}
     */
    private static int indexOfPlaceholder(String text, String key) {
        int plainIndex = text.indexOf('$' + key);
        int bracedIndex = text.indexOf("${" + key + '}');
        if (plainIndex < 0) {
            return bracedIndex;
        }
        if (bracedIndex < 0) {
            return plainIndex;
        }
        return Math.min(plainIndex, bracedIndex);
    }

    /**
     * 占位符实际长度：$XXX 为 1+len，${XXX} 为 3+len
     */
    private static int placeholderLengthAt(String text, int index, String key) {
        return text.startsWith("${", index) ? key.length() + 3 : key.length() + 1;
    }

    /**
     * 替换占位符，同时支持 $XXX 与 ${XXX}；值为 null 时按空串处理
     */
    private static String replacePlaceholder(String text, String key, String value) {

        if (text == null) {
            return null;
        }
        String replacement = value == null ? "" : value;
        String braced = "${" + key + '}';
        if (text.contains(braced)) {
            text = text.replace(braced, replacement);
        }
        return text.replace('$' + key, replacement);
    }

    /**
     * 抹掉（替换为空）残留的同名占位符
     */
    private static String stripPlaceholder(String text, String key) {
        if (text == null) {
            return null;
        }
        return text.replace("${" + key + '}', "").replace('$' + key, "");
    }

    /**
     * 模板里的 CRLF / CR 统一成 LF：DCEP_BATCH_TASK_CFG 的模板可能从 Windows 侧维护，
     * 混着 \r\n 会在分页之间、分页与文件尾之间多出空行
     */
    private static String normalizeLineEndings(String text) {
        if (text == null || text.indexOf('\r') < 0) {
            return text;
        }
        return text.replace("\r\n", LINE_SEPARATOR).replace('\r', '\n');
    }

    private static boolean endsWithLineSeparator(String text) {
        return text != null && text.endsWith(LINE_SEPARATOR);
    }

    /**
     * 从 XML 声明里取编码，取不到就用默认的 GBK
     */
    private static Charset resolveCharset(String xmlHeader) {

        if (xmlHeader != null) {
            Matcher matcher = XML_ENCODING_PATTERN.matcher(xmlHeader);
            if (matcher.find()) {
                String encoding = matcher.group(1);
                try {
                    return Charset.forName(encoding);
                } catch (IllegalArgumentException e) {
                    log.warn("XML 声明中的编码[{}]不受支持，回退到 {}", encoding, DEFAULT_CHARSET.name());
                }
            }
        }
        return DEFAULT_CHARSET;
    }

    private static void closeQuietly(Writer writer) {
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
                // 初始化失败路径，忽略关闭异常
            }
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("删除临时文件失败: {}", path);
        }
    }

    private static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }
}
