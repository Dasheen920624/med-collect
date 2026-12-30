# 医疗文献采集系统 Docker 部署与更新

## 2026-12-30 扫描 PDF 识别与双栏原文核对

3.27 发行 `0.1.36-20261230-122714-a0151472f8fa`，JAR SHA-256 为 `a0151472f8fab4cec3996257386a7758d8d436b0af2dba040f13e4073e668feb`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261230-122714-a0151472f8fa/`，前一发行为 `0.1.36-20261230-102942-6967ca743aa7`。沿用现有 Oracle 表、原件卷和语言配置。回退时按本文「回滚」切换上一个镜像，已保存的稿件和原件可继续查阅。

镜像增加本机 Tesseract 和英文、简繁中文、法文、德文、西班牙文语言包，构建时需要访问 Ubuntu 软件源或复用本地依赖层。进入 3.27 的应用容器执行 `tesseract --list-langs` 可核对语言包。`MEDCOLLECT_PDF_OCR_COMMAND` 默认 `tesseract`，`MEDCOLLECT_PDF_OCR_LANGUAGES` 默认 `eng+chi_sim+chi_tra+fra+deu+spa`。变更后重建应用容器。解析时按 PDF 页识别，使用应用临时目录，单页限时 35 秒，每次读取的识别预算为 20 分钟，最多同时处理两页。长篇扫描件若提示识别超时，可按章节拆分后再解析。

Vue 构建及 70 项 Java 测试通过。发布前在 3.27 使用独立 H2 库和真实模型验收两页无文字层的英文 PDF。第 2 页双栏识别顺序为通栏标题、左栏方法、右栏结果、通栏注释。翻译开启和关闭时分别生成简体中文和英文草稿，浏览器均能从 OCR 摘录跳到第 2 页，下载的原件 SHA-256 一致。隔离实例关闭业务同步，验收结束后已清理。

上线后 3.27 的容器健康，运行镜像及 JAR 指纹与验收版本一致。容器内 OCR 回读本次样件第 2 页的结果与隔离验收逐字一致。采集配置页的翻译开关保持开启，正式原件列表按测试题名回查为 0 条。验收记录位于 `/zoesoft/med-collect/operations/pdf-ocr-20261230/`。[开发交接](handoff.md#节点-73--扫描-pdf-识别与依据页码)

## 2026-12-30 多语言知识翻译开关

3.27 发行 `0.1.36-20261230-102942-6967ca743aa7`，JAR SHA-256 为 `6967ca743aa74f13d33923a0edeb9699c9965189ce20a643012c959dd2f91e9a`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261230-102942-6967ca743aa7/`，回退发行是 `0.1.36-20261217-142321-593ce656c8fe`。

管理员在「系统设置 → 采集配置」保存「多语言知识翻译成中文」。默认开启。保存后，新提交的模型解析以及主动重新解析使用所选语言。已入队的任务及重试沿用提交时的语言。PDF 保留原件、原文摘录与依据页码。

Oracle 由 Liquibase 执行 `019-knowledge-language.sql`，增加默认配置及稿件、解析任务的语言列。回退前应核对待执行和运行中的原文语言任务，待其处理完毕后切换。应用回退时保留新增配置和列。

Vue 构建和 69 项 Java 测试通过。隔离库用 `deepseek-flash` 对合成的英文和法文 PDF 实测，开启时生成中文稿，关闭时生成对应原文语言的稿件，证据页与原件指纹通过回读。3.27 已完成 Oracle 迁移，容器健康，管理员页面显示开关且默认开启。生产与隔离验收记录位于 `/zoesoft/med-collect/operations/knowledge-language-20261230/`。[开发交接](handoff.md#节点-72--多语言知识翻译开关)

## 2026-12-17 单份原件上限调整为 2 GiB

3.27 发行 `0.1.36-20261217-142321-593ce656c8fe`，JAR SHA-256 为 `593ce656c8fe4f60a5b2aee183f3d753a13df0c9332a92a6e710cfb307ad419f`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261217-142321-593ce656c8fe/`。回退发行是 `0.1.36-20261217-103412-bd1fe3e8bd65`。本次使用现有 Oracle 表和原件卷。

采集端手工上传与业务附件同步的单份限制统一为 **2 GiB（2,147,483,648 字节）**。文件类型共用这一上限。应用的 multipart 请求上限为 2,049 MiB，含 1 MiB 表单开销。为采集端加设反向代理时，上传路由需允许这一请求大小。已有的 4 GiB 内原件仍可打开和下载。超过 2 GiB 的历史原件需要上传到业务系统时，采集端会提示并拦截同步。

Vue 生产构建和 68 项后端测试通过。隔离环境以浏览器上传恰好 2 GiB 的 DOCX，完整下载后 SHA-256 一致。直接向接口传入多 1 字节的文件返回 HTTP 413，文献原文列表无该文件。业务附件超限的接口测试确认未创建目标知识。3.27 容器健康，两个手工上传入口均显示 2 GB 上限并在发送前提示超限。验收凭据在 `/zoesoft/med-collect/operations/upload-2g-20261217/`。[开发交接](handoff.md#节点-71--单份原件上限调整为-2-gib)

此前从 3.27 实传 3 GiB 时，4.23 上传服务返回 `Java heap space`。2 GiB 为采集端限制，业务端的满载接收和知识页下载须另行实传验收。故障复测记录位于 `/zoesoft/med-collect/operations/word-3g-live-20261217/retest-1411/`。

## 2026-12-17 统一原件上传与业务附件

3.27 发行 `0.1.36-20261217-103412-bd1fe3e8bd65`，JAR SHA-256 为 `bd1fe3e8bd658b17337308d14ae90c731f0c3297d0c46e4b883def1a4c23126e`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261217-103412-bd1fe3e8bd65/`，前一发行是 `0.1.36-20261217-101815-ab9a89c5cc83`。沿用 Oracle 表结构与原件卷。

手工上传与业务附件同步的单份上限均为 **3 GiB（3,221,225,472 字节）**。应用使用同一上限校验文件，multipart 单次请求可以额外容纳 1 MiB 的表单开销。历史版本中已存入的 4 GiB 内原件仍可下载。手工上传支持 PDF、DOC、DOCX、PNG、JPG、JPEG、GIF、BMP、TXT、CSV、XLS、XLSX、HTML。文件使用原件卷的 `.uploads` 暂存，通过校验后移动到原件目录。Oracle 存储原件路径、摘要和文件指纹。文本和办公文件提供限长文字预览，完整内容和排版可下载原件查看。较大的旧版 DOC 可能仅能下载。网站抓取与业务文献导入沿用各自的下载限制。

业务附件允许 PDF、DOC、DOCX、PNG、JPG、JPEG、GIF、BMP。手工上传在选中超限文件时提示文件名。若历史原件超过 3 GiB，审核页会提醒并停用附件同步操作，接口在写入业务记录前核验大小。其他格式原件由采集端保留，继续支持同步审核后的知识内容。

同步时先上传原件并回读指纹，再写知识和绑定附件。PDF 知识页链接打开预览，Word 和图片链接下载原件。标题、类别、摘要、原件 SHA-256 和知识页链接都通过回读后，采集端登记同步完成。管理端的「修复业务原件链接」适用于采集系统首建、停用、未发布且未锁定的最新版本，补绑或修复后登记同步版本。[开发交接](handoff.md#节点-70--统一原件上传与业务附件)

负责 4.23 上传服务的人员应核对 multipart 的单份文件、总请求及网关限制。按 3 GiB 接收原件时，总请求需要额外容纳 multipart 开销，例如 `3073MB`。参考业务源码 `jc-common/src/main/java/com/zoe/boot/upload/UploadService.java` 的 `saveFile` 使用 `MultipartFile.getBytes()`。若现网仍使用该实现，需要让业务附件直接流式写入磁盘，并以实际文件完成接收、下载和指纹联调。采集端大于 100 MiB 的业务附件上传请求超时为 15 分钟。[Spring Boot multipart 配置](https://docs.spring.io/spring-boot/3.5/api/java/org/springframework/boot/autoconfigure/web/servlet/MultipartProperties.html) · [Nginx 请求体上限](https://nginx.org/en/docs/http/ngx_http_core_module.html#client_max_body_size)

Vue 构建和 68 项 Java 测试通过。隔离环境用浏览器上传恰好 3 GiB 的 DOCX，验证超限 1 字节提示、文字预览、跨 2 GiB 分段读取以及完整下载指纹。图片、超过 20 MiB 的 CSV 和 XLSX、HTML 和 TXT 均完成预览与下载检查。业务附件超限拦截通过接口测试。3.27 的两个手工上传入口均通过 3 GiB 提示复验。4.23 完成了现有 Word 原件的知识页下载和指纹回读。本次 3 GiB 满载传输在采集端验收。凭据保存于 `/zoesoft/med-collect/operations/unified-originals-20261217/`。

## 2026-12-17 4 GB PDF 上传与进度

该次发行 `0.1.36-20261217-090340-5186c2e4f753`，JAR SHA-256 为 `5186c2e4f753f95358a73eb32c6397493e578c26bed29f758a61698441e284af`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261217-090340-5186c2e4f753/`。该次切换前的发行是 `0.1.36-20261216-174533-501735ce1fba`。应用沿用 Oracle 表结构和原件卷。

手工上传单份 PDF 上限为 4 GiB，即 4,294,967,296 字节。其他格式单份上限为 20 MiB。Spring Boot 的 multipart 单次请求上限为 4097 MiB，包含表单开销。若在应用前加设代理，需要让上传路由接受这一请求大小，并给足大文件传输时间。[Spring Boot multipart 配置](https://docs.spring.io/spring-boot/3.5/api/java/org/springframework/boot/autoconfigure/web/servlet/MultipartProperties.html)

上传目录位于原件卷的 `originals/.uploads`，对应 3.27 的 `/zoesoft/med-collect/state/originals/.uploads`。传输临时文件和最终 PDF 使用同一卷，校验成功后移动到原件目录。磁盘空间按并发上传和历史文件留量。排查异常退出留下的临时文件时，先核对当前上传与文件时间，避免移除正在处理的原件。

Vue 生产构建和 66 项后端测试通过。隔离环境中，Chromium 上传了恰好 4 GiB 的 PDF，核对了进度及入库提示、超限提醒、第一页预览、跨 2 GiB 和文件末尾的分段读取、完整下载和 SHA-256。3.27 的 Oracle 容器通过健康检查。现网两个手工上传入口均通过上限提示复验，并回读了既有 PDF 与 Word 原件。验收凭据位于 `/zoesoft/med-collect/operations/upload-4g-20261217/`。[开发交接](handoff.md#节点-69--4-gb-pdf-上传与进度)

## 2026-12-16 大 PDF 上传与 Word 原件

该次发行 `0.1.36-20261216-174533-501735ce1fba`，JAR SHA-256 为 `501735ce1fba323047d0cd7bf66418da90b46a56039fd3267912d8f4edbc32b9`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261216-174533-501735ce1fba/`。应用使用现有 Oracle 表结构和原件卷，容器通过健康检查。该次切换前的发行是 `0.1.36-20261214-160804-7167f007d44e`。

手工上传单份 PDF 最大 100 MiB，现有其他格式单份最大 20 MiB。Spring Boot 的单次 multipart 请求上限为 101 MiB，上传过程使用可写的临时目录。PDF 入库校验、分页预览与下载使用磁盘文件，同步附件时传输原始文件。配置反向代理时，上传入口应允许 101 MiB 的请求体。Word 的浏览器预览使用提取文字，原件下载保留完整排版。

Vue 生产构建和 66 项后端测试通过。隔离环境验证实际的 305 页 PDF 可上传、翻页、分段读取和下载，超过上限返回 HTTP 413。现网重新上传《局部解剖学（第10版）》至原任务，原文待核验。核对《实用中医骨伤学》的 Word 下载及 4.23 原业务 ID 的第 2 版附件。验收凭据位于 `/zoesoft/med-collect/operations/original-files-20261216/`。[开发交接](handoff.md#节点-68--大-pdf-上传与-word-原件)

## 2026-12-14 地址检测弹窗

该次发行 `0.1.36-20261214-160804-7167f007d44e`，JAR SHA-256 为 `7167f007d44e4a5507f2b12d0cc9dc05c7cec018f10c5b6d5c82cff7adeec370`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261214-160804-7167f007d44e/`。Oracle 应用容器通过健康检查。该次切换前的发行是 `0.1.36-20261214-155810-30c4323dfe1c`。

Vue 生产构建和 65 项后端测试通过。隔离环境验证弹窗展示所选地址的成功和失败结果，关闭后可继续编辑。现网用国家卫生健康委员会的配置地址回读到 PDF 可读取。验收凭据位于 `/zoesoft/med-collect/operations/capture-address-dialog-20261214/`。[开发交接](handoff.md#节点-67--地址检测弹窗)

## 2026-12-14 资料来源地址悬浮显示

该次发行 `0.1.36-20261214-155810-30c4323dfe1c`，JAR SHA-256 为 `30c4323dfe1c95f5b4f1279587734e5eea44c05718942bf35426b83c7084b6db`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261214-155810-30c4323dfe1c/`。Oracle 应用容器通过健康检查。该次切换前的发行是 `0.1.36-20261214-154102-d84290a78e0b`。

Vue 生产构建和 65 项后端测试通过。现网复验来源选择列表仅显示名称，悬停提示提供完整网址，名称和网址均可检索。验收凭据位于 `/zoesoft/med-collect/operations/source-tooltip-20261214/`。[开发交接](handoff.md#节点-66--资料来源地址悬浮显示)

## 2026-12-14 来源多选与采集地址检测

该次发行 `0.1.36-20261214-154102-d84290a78e0b`，JAR SHA-256 为 `d84290a78e0bd638195aa302cfe4c75cbc8a5f6a734efd29c0d5f12d107aecad`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261214-154102-d84290a78e0b/`。Oracle 应用容器通过健康检查，沿用现有表结构和原件卷。该次切换前的发行是 `0.1.36-20261214-152131-1350fcc930cb`。

Vue 生产构建和 65 项后端测试通过。隔离环境验证按名称和网址查找来源、勾选两项、保存后回显以及两个配置地址原文入库。现网复验百度百科地址拒绝服务器访问，地址检测显示 HTTP 403。另从已配置的国家卫生健康委员会来源采集一份指南，18 页 PDF 下载回读与入库指纹一致，原文待核验。4.23 写入为 0。验收凭据位于 `/zoesoft/med-collect/operations/capture-targets-20261214/`。[开发交接](handoff.md#节点-65--来源多选与采集地址检测)

## 2026-12-14 缺少知识出处时继续审核

该次发行 `0.1.36-20261214-152131-1350fcc930cb`，JAR SHA-256 为 `1350fcc930cb0bc5f189ae65f963d5822a9e5d3afdaf9dfc49efbfca4f860d5a`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261214-152131-1350fcc930cb/`。Oracle 应用容器通过健康检查，沿用现有表结构和原件卷。该次切换前的发行是 `0.1.36-20261211-163323-69ecfcdcbb04`。

Vue 生产构建和 64 项后端测试通过。隔离环境验证未登记出处的 PDF 完成人工审批、同步和回读。现网只读复验待审稿《中医骨伤科学（新世纪第五版）》V6，刷新后仍可看到出处提示和可用的「人工审核通过」按钮。稿件、原文和历史记录的前后指纹一致。4.23 写入为 0。凭据位于 `/zoesoft/med-collect/operations/optional-provenance-20261214/`。[开发交接](handoff.md#节点-64--缺少知识出处时继续审核)

## 2026-12-11 合并相同原文

该次发行 `0.1.36-20261211-163323-69ecfcdcbb04`，JAR SHA-256 为 `69ecfcdcbb044af1bc50f576691ce2746fae73f7944761f850a6df0ffa0eb01f`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261211-163323-69ecfcdcbb04/`。Oracle 应用容器通过健康检查。该次切换前的发行是 `0.1.36-20261211-153327-beeea692f348`。

Liquibase 变更 `018-original-merge.sql` 增加原文合并引用和索引。应用回退时保留这些数据，旧版按各自的原文记录展示。Vue 生产构建和 63 项后端测试通过。用实际 PDF 在隔离环境验证了原文、知识入口和采集历史。现网合并凭据位于 `/zoesoft/med-collect/operations/tongue-guide-merge-20261211/`。[开发交接](handoff.md#节点-63--舌癌指南原文合并)

## 2026-12-11 文献查重与审核复用

该次发行 `0.1.36-20261211-153327-beeea692f348`，JAR SHA-256 为 `beeea692f34819b5140bde40e6b333bf89dcfd5bfcf30c2ccbf0ad592af9adc0`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261211-153327-beeea692f348/`。Oracle 应用容器通过健康检查。该次切换前的发行是 `0.1.36-20261211-145256-eb3a7bf79e9c`。

Liquibase 变更 `017-collection-identity.xml` 为新原文增加两项指纹唯一索引，并为 238 份可定位正文的历史网页和 866 条采集记录补录查重索引。应用回退时保留新增列和索引，旧版继续使用原有采集查重规则。Vue 生产构建和 62 项后端测试通过。隔离环境从上个发行升级并验收跨地址采集、网页变化和重复送审。现网回读两组历史相同 PDF 及 4.23 样本记录。凭据位于 `/zoesoft/med-collect/operations/collection-identity-20261211/`。[开发交接](handoff.md#节点-61--文献查重与审核复用)

## 2026-12-11 入库筛选与原文批量移除

该次发行 `0.1.36-20261211-145256-eb3a7bf79e9c`，JAR SHA-256 为 `eb3a7bf79e9c6c879f601dc869bd3fd14ea74c8aec0fe86935675b2cb7f8db6f`。发行目录在 `/zoesoft/med-collect/releases/0.1.36-20261211-145256-eb3a7bf79e9c/`。Oracle 应用容器通过健康检查，沿用原件卷和表结构。该次切换前的发行是 `0.1.36-20261211-141605-07fc7d519753`。应用回退后，已归档原文继续按原有逻辑从工作台隐藏。

Vue 生产构建和 60 项后端测试通过。隔离环境回放 CSC 批次的 38 个网页，6 份原文入库、32 份过滤。浏览器验证单条及批量移除。现网归档同一批次的 32 条非文献网页，回读核对 38 份原件指纹和批次记录。业务写入为 0。验收凭据位于 `/zoesoft/med-collect/operations/capture-quality-20261211/`。[开发交接](handoff.md#节点-60--入库筛选与原文批量移除)

## 2026-12-11 知识来源归档与移除

该次发行 `0.1.36-20261211-141605-07fc7d519753`，JAR SHA-256 为 `07fc7d5197530c41d9210b4cbf439997e7ec6d31b70b7d6988ad8788efda7368`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261211-141605-07fc7d519753/`。Oracle 已执行 `016-source-archive.sql` 的四项变更，容器通过健康检查。该次切换前的发行是 `0.1.36-20261211-105656-8af8251c1b6d`。应用回退时保留归档字段和索引，前版列表会按原逻辑显示这条停用来源。

Vue 生产构建和 58 项后端测试通过。隔离环境验证有引用时归档、无引用时移除及历史查看。现网归档 AHA 专业指南页，回读关联任务、执行详情、操作日志和前后指纹。凭证存放在 `/zoesoft/med-collect/operations/source-archive-20261211/`。[开发交接](handoff.md#节点-59--知识来源归档与移除)

## 2026-12-11 模型分配知识子类

该次发行 `0.1.36-20261211-105656-8af8251c1b6d`，JAR SHA-256 为 `8af8251c1b6d2426f9f94ad3700ee76753cd845db0e55dfcb273fe4ac76408b2`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261211-105656-8af8251c1b6d/`。Oracle 应用容器通过健康检查。该次切换前的发行是 `0.1.36-20261211-102147-44e87faa91fe`。

Vue 生产构建和 55 项后端测试通过。真实 `deepseek-flash` 从业务目录为肌电图共识分配神经内科 `1702`，在隔离环境完成解析、旧稿分类调整、4.23 查重及审批按钮复核。现网对同一待审稿保存子类并重做查重，V8 的查重结论为拟新增。验收凭证保存在 `/zoesoft/med-collect/operations/auto-subclass-20261211/`。[开发交接](handoff.md#节点-58--模型分配知识子类)

## 2026-12-11 解析出处与审核补录

该次发行 `0.1.36-20261211-102147-44e87faa91fe`，JAR SHA-256 为 `44e87faa91fe7c9890a60a97b6ceb09b4702c3f9dbfb785f376279acf4f7a50e`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261211-102147-44e87faa91fe/`，Oracle 应用容器通过健康检查。该次切换前的发行是 `0.1.36-20261211-094450-751655bcb40c`。

Vue 生产构建和 53 项后端测试通过。隔离环境使用 `deepseek-flash` 解析报障原件，生成摘要并带入题录和 PDF 第 1 页。模拟预审核响应截断后，在同一待审稿录入修订依据并回读。上线后从现网稿件打开原文、提取出处并跳到第 1 页，核对实际稿件状态与版本。验收凭据位于 `/zoesoft/med-collect/operations/review-evidence-20261211/`。[开发交接](handoff.md#节点-57--解析出处与审核补录)

## 2026-12-11 扫描 PDF 预览修复

该次发行 `0.1.36-20261211-094450-751655bcb40c`，JAR SHA-256 为 `751655bcb40c64dee645c4f150dc063abef38efea17182610611ac4deba85805`。发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261211-094450-751655bcb40c/`，应用容器通过健康检查。该次切换前的发行是 `0.1.36-20261210-151450-4d240cf17ce7`。

Spring Boot JAR 加入 `jbig2-imageio` 3.0.5。PDFBox 通过该扩展解码扫描页的 JBIG2 图像。上传扫描件后，回归测试检查预览图中的图形像素及白色背景。Vue 构建和 50 项后端测试通过。[PDFBox 运行依赖](https://pdfbox.apache.org/3.0/dependencies.html)

现网使用报障原件复验 15 页正文渲染，并在「静态知识解析」实测首页、下一页及跳转末页。入库原件的 SHA-256 校验一致，审核仍为待审核。验收数据位于 `/zoesoft/med-collect/operations/pdf-jbig2-20261211/`。[故障交接](handoff.md#节点-56--扫描-pdf-预览修复)

## 2026-12-11 交付验收

交付验收时，3.27 运行发行 `0.1.36-20261210-151450-4d240cf17ce7`。验收核对了容器健康、该版 JAR 指纹、Oracle 表空间、PDF 与 HTML 文件指纹及 SearXNG 连通。程序、静态资源和依赖均与当时的干净构建一致。生产回读凭据保存在 `/zoesoft/med-collect/operations/final-delivery-20261211/`。[最终交付与验收](final-delivery.md)

## 2026-12-10 按子类和 ICD-10 解析 PDF

3.27 当日发行 `0.1.36-20261210-151450-4d240cf17ce7`，JAR SHA-256 为 `4d240cf17ce708d6355416a6d2cff622458f69300d30a2411d33e8c516e31c44`。Vue 生产构建通过，后端程序和依赖与通过 49 项测试的解析发行一致。应用容器在 Oracle 配置下健康。模型摘录位置及人工确认的依据页通过现有操作日志表保存。

发行目录为 `/zoesoft/med-collect/releases/0.1.36-20261210-151450-4d240cf17ce7/`，沿用 `operations/manuals-supplement-20261130/deploy_business_metadata.sh` 部署。回退指针 `previous.env` 指向 `0.1.36-20261210-150705-28b1c3385a96`，该版已包含解析功能。回到本节点之前可选 `0.1.36-20261210-141344-8781541fe78f`。操作参见本文的 Docker 发行回退步骤。

现网确认使用已收录的 43 页《中国心肌病综合管理指南2025》，验收记录及截图见开发交接。[采集工作台](http://192.168.3.27:18085/) [开发交接](handoff.md)

## 2026-12-10 原型核查与工作台更新

3.27 运行发行 `0.1.36-20261210-141344-8781541fe78f`，JAR SHA-256 为 `8781541fe78ff2a26002b3c2b0901c85814d9d3f23d37626aacd49feefe8e2ac`。Vue 使用 Node 24 构建，Spring Boot 使用 JDK 21 构建并通过 48 项后端测试。应用沿用现有 Oracle 表结构和原件卷。容器健康，`previous.env` 指向 `0.1.36-20261204-174859-9f4747321fdf`。[采集工作台](http://192.168.3.27:18085/)

发行目录在 `/zoesoft/med-collect/releases/0.1.36-20261210-141344-8781541fe78f/`。使用 `sha256sum -c SHA256SUMS` 校验 JAR，部署脚本为 `/zoesoft/med-collect/operations/manuals-supplement-20261130/deploy_business_metadata.sh`。切换时脚本先校验、构建镜像并等待容器健康，再更新发行指针。需要回退时沿用本页的 Docker 发行回退步骤。

来源列表的创建与修改信息来自既有操作日志。文献「编辑资料」使用 `PUT /api/materials/{id}/metadata` 保存当前修订及本次调整的分类。解析子类多选沿用现有 `POST /api/materials/{id}/parse-jobs` 批量队列。核验清单和截图归档于 `/zoesoft/med-collect/operations/ui-prototype-20261210/`。[逐项核验](collection-audit.md#2026-12-10-原型页面与采集工作台对照)

## 2026-12-08 检验检查说明书来源配置

3.27 在 `/zoesoft/med-collect/config/app.env` 的 `MEDCOLLECT_MANUAL_SOURCE_HOSTS` 中追加 `wap.china-pharmacy.com` 和 `www.hnpa.org.cn`。分别核对《中国药房》单篇原件和湖南省药学会发布的《中南药学》整期原件，并通过采集端核对入库指纹。12 月 4 日续办中另登记了 `journal.china-pharmacy.com`。

本次用 `docker compose --env-file release.env up -d --no-deps --force-recreate app` 重新加载配置，镜像为 `med-collect:0.1.36-20261204-174859-9f4747321fdf`。Docker 健康检查通过，工作台和 CSRF 接口响应正常，管理员仪表盘及两端说明书同步回读通过。[采集工作台](http://192.168.3.27:18085/)

变更前配置备份为 `/zoesoft/med-collect/operations/manual-expansion-20261204/coverage-20261208-app-env.before.sZeMsX`，权限为 `0600`。需要回退这两个来源的配置时，先核对当前配置和备份的差异，恢复所需的来源项后按同一命令重建应用容器。当前来源清单和原文核验记录见交接包中的 `20261208-source-config.json`。[说明书核验记录](manual-coverage-20261208.md)

## 2026-12-04 检验检查说明书续办与 PDF 回读修复

3.27 已部署 `0.1.36-20261204-174859-9f4747321fdf`。服务使用 `/zoesoft/med-collect` 下的 Docker 和 Oracle 配置。JAR SHA-256 为 `9f4747321fdfef1ece9de4f91980c60aac24df4b5d80a904033f7a51089c9c1f`。46 项后端测试通过，现网容器健康。`previous.env` 指向本次中间发行 `0.1.36-20261204-173946-7f0195a56aea`。需要回退整个节点时使用 `0.1.36-20261204-161448-2c6bbb19a265`。[采集工作台](http://192.168.3.27:18085/)

4.23 保存正文时可能将附件文件名中的半角空格和括号转为 URL 编码。新版在比较采集端生成的 PDF 预览链接时按同一个文件名核对，并通过附件接口恢复在新标签页打开的链接。回读仍核对正文、附件所属记录、文件名、预览参数、原件指纹和版本。发布前核对业务和采集两端的回执。

4 份已写入正文的稿件从采集端原修订继续同步。该批的原件、差异、版本与最终回读保存于 `/zoesoft/med-collect/operations/manual-expansion-20261204/`。续办前使用目录内的 `SHA256SUMS` 校验凭据，查看 `final/` 和各批审核依据。[续办清单](manual-expansion-20261204.md)

## 2026-12-04 PDF 新标签页预览

3.27 部署发行 `0.1.36-20261204-161448-2c6bbb19a265`，JAR SHA-256 为 `2c6bbb19a2657295d06f8e69e4c0c329e6c4c4a1a25e11964ec8c280c0acfbcd`。Docker 使用 Oracle 配置，45 项后端测试通过。回退本次兼容更新时使用 `0.1.36-20261204-155928-2b11026cf9d9`，回退本次 PDF 预览功能时使用 `0.1.36-20261204-140608-5b72bf0f45c9`。本次应用更新沿用既有数据库表。

采集系统用可读的 PDF 文件名上传原件，在业务附件目录中以稿件 ID 和文件指纹区分同名文献。业务文件预览接口对部分半角符号有限制，采集端用对应的全角符号上传；原件字节保持一致。4.23 附件接口生成带 `target="_blank"` 和 `preview=1` 的预览链接。知识检索详情接口返回该链接，后续修改同一知识时也会恢复附件的预览属性。

已有独立 PDF 附件的知识可由管理员调用 `POST /api/knowledge/{id}/pdf-preview-link`，请求包含当前 `revision`。入口核对采集首建凭据、最新版本、业务分类、锁定状态和 PDF 指纹，沿用业务 ID 及附件 ID。成功后增加采集端技术修订记录。原附件的历史地址可从旧版本追溯。混有独立文字或链接的参考文献需通过原有审阅流程核对。

启动、业务接口回读及历史链接处理凭据位于 `/zoesoft/med-collect/operations/pdf-tabs-20261204/`。按同目录的发行描述和校验清单恢复处理。先核对业务端发布、启用和原件状态，再提交需要修复的稿件。[核验与交接](pdf-preview-20261204.md)

## 2026-12-04 临床指南原件与发布复核

3.27 部署发行 `0.1.36-20261204-140608-5b72bf0f45c9`。JAR SHA-256 为 `5b72bf0f45c9f1034c77d24e18219c87ae1eacca2ead7fd5ff7d1cc438689fc7`。服务在 `/zoesoft/med-collect` 继续使用 Docker 和 Oracle。本次未追加数据库迁移，45 项后端测试及容器健康检查通过。若需回退整个节点，使用节点开始前的发行 `0.1.36-20261202-175029-f4b69742c918`。容器回退只切换应用发行，已保存的 4.23 记录和版本沿用业务管理流程复核。[采集工作台](http://192.168.3.27:18085/)

| 管理员入口 | 办理条件与回读 |
| --- | --- |
| `PUT /api/materials/{id}/provenance` | 原件已审核通过。提交当前修订号、PDF 的 SHA-256、权威发布机构和 HTTPS 原件地址。网址写入原文的「原始来源」。 |
| `POST /api/knowledge/{id}/business-publication`，`STOP` | 校验最新版本、采集首建回执、业务类别及锁定状态。撤回发布并回读停用状态。 |
| `POST /api/knowledge/{id}/guide-quality-revision` | 从已停用、已同步的采集首建 PDF 指南生成待审修订稿。更正原件须同题名，已通过原件审核，并带已核发布信息。 |
| 审批、同步及 `GET /api/knowledge/{id}/sync-receipt` | 按当前修订号核对摘要、出处、字典、相似项和原件。同步沿用原业务 ID。更正附件沿用经核对的附件 ID，检查新文件指纹和中文链接。 |
| `POST /api/knowledge/{id}/business-publication`，`PUBLISH` | 对已同步复核稿再次比较类别、摘要、出处、字典和唯一业务附件，通过后发布启用。办结回读有效、发布和启用状态。 |
| `POST /api/knowledge/{id}/business-publication`，`REMOVE_DUPLICATE` | 提交已停用的采集首建记录及其原业务对照 ID。仅在两条记录各有一份 PDF 且原件指纹完全相同时删除采集新增项，按业务 ID、知识类型和 `validFlag=-1` 回读。 |

批次检查点、原业务只读基线和最终回读存放于 `/zoesoft/med-collect/operations/oral-remediation-20261204/`。恢复时先按原业务 ID 核对状态和采集版本号，再续办尚未完成的步骤。已同步的修订稿先回读，已删除的业务记录先查询删除状态。首次切换及删除回读修正的发行文件保留在该目录。[95 条指南逐条回读](oral-remediation-20261204.md)

## 2026-12-02 固定分页与审核队列

3.27 现网发行 `0.1.36-20261202-175029-f4b69742c918`，JAR SHA-256 为 `f4b69742c918b79a90af5e85bdad0c4e8a91b2147c8376b446b7365c179ee774`。容器使用 Oracle 配置，部署目录为 `/zoesoft/med-collect`。`previous.env` 指向本轮中间发行 `0.1.36-20261202-174531-47b03c06a517`，本轮变更前的发行是 `0.1.36-20261202-170023-ca4da9c5d2bd`。[知识审核管理](http://192.168.3.27:18085/#knowledge)

沿用下文的 JDK 21、Node 24 构建和发行切换步骤。Liquibase 的 `db/015-review-lists.sql` 给知识业务 ID 与同步版本追加两个索引，回退应用时可保留索引。API 的 `queue` 和 `includeHistory` 是审核列表的可选参数。沿用已有 API 参数仍可检索完整的活动稿件记录。

验收快照、现网接口耗时和浏览器记录位于 `/zoesoft/med-collect/operations/list-review-20261202/`。通过 `sha256sum -c handoff.SHA256SUMS` 校验本轮快照。回归时打开「知识审核管理」，检查默认待审数、办理记录的历史版本开关，再切换每页条数、翻页和跳页。核查原文列表、解析状态、来源、分类和账号的搜索时，按部署前后的同一条件比较条数及接口耗时。[核查记录](collection-audit.md#2026-12-02-列表分页与审核条数)

## 2026-12-02 后台解析与审批质控

现网发行 `0.1.36-20261202-170023-ca4da9c5d2bd`。JAR SHA-256 为 `ca4da9c5d2bde576da397d9c745bab70ad50bcad72491f78cca5ec511343e0ec`，`previous.env` 指向 `0.1.36-20261201-191557-b91dbefdbca8`。应用使用 3.27 的 `/zoesoft/med-collect` Docker 服务和 Oracle。[工作台](http://192.168.3.27:18085/)

沿用下节的 JDK 21、Node 24 构建和发行检查。Liquibase 的 `db/014-parse-queue.sql` 增加后台解析状态、提交人、请求、结果 ID 与错误记录，以及队列索引。回退应用时保留迁移列。已排入的后台任务在恢复本版后继续办理。通过「静态知识解析 → 查看进度」查阅队列。异常重启时，已经开始的未完成请求在开始满 30 分钟后可按原设置重试。每次可提交 50 项，两个工作线程处理队列。旧的 `POST /api/materials/{id}/drafts` 继续供既有脚本使用。

验收保存于 `/zoesoft/med-collect/operations/usability-20261202/`。其中 `stage-result.json` 记录国家卫生健康委员会 PDF 的入库指纹、真实模型正反样本、字典及定位结果。`deploy-before.json` 和 `deploy-after.json` 记录发行切换前后的 Oracle 计数。`authority-preflight.json`、`authority-result.json` 和 `native-after.json` 记录说明书专项字典、同步版本及独立回读。继续复核存量时使用本目录的 `authority-review-remaining.json`。

## 2026-12-01 原型核对与逐项目解析

现网发行 `0.1.36-20261201-191557-b91dbefdbca8`，JAR SHA-256 为 `b91dbefdbca86154c24cc0a2771aa9c8999ad640ae1d5a571db1f8f88d797cff`。应用在 3.27 的 `/zoesoft/med-collect` 使用 Docker 和 Oracle 配置运行。该发行的 `previous.env` 指向 `0.1.36-20261201-190935-74252be6b51c`，包含本次两项数据库迁移。[正式工作台](http://192.168.3.27:18085/) [逐模块验收](collection-audit.md#2026-12-01-采集系统逐模块对照)

构建环境为 JDK 21 和 Node 24。先执行 `pnpm --dir web run build`，再执行 `mvn -B -f backend/pom.xml clean verify`。将 JAR 命名为 `med-collect.jar`，与 `deploy/Dockerfile`、`SHA256SUMS` 一并传到服务器 `releases/<发行号>/`。本版使用 `operations/manuals-supplement-20261130/deploy_business_metadata.sh <发行号>` 打包和切换容器。脚本校验 JAR 和基础镜像，持部署锁等待新容器健康，失败时恢复前版。后续改 Maven 版本时也需更新该脚本的版本匹配条件。

Oracle 的 `db/013-parse-target.sql` 分别在 `MC_KNOWLEDGE` 和 `MC_PARSE_ATTEMPT` 增加可空 `PARSE_TARGET_KEY`。旧稿继续按原模板读取。新增的按项目解析使用「原文、业务类型、子类、字典关系和值」区分结果，重复请求沿用请求 ID。回退时保留新增列和已经生成的原件、知识、引文及审核记录。如切换到仅支持按模板解析的历史版本，请在恢复本版后办理新的多项目解析。

验收时先在隔离库走通原件上传、双目标模型解析、原文依据定位和账号配置。现网使用已有业务 ID 回读。工作台复查入口依次为「静态知识解析 → 查看解析结果」「知识审核管理 → 详情 → 核验 4.23 当前内容」。浏览器可以验证列表返回、分页、原文预览、引导办理及单步处理。业务写入回归在独立测试环境覆盖新增、更新、相同跳过、业务原生 ID 保护和中断恢复。

服务器 `operations/prototype-audit-20261201/` 保存原型菜单与列表、变更前后统计、耗时样本和浏览器验收回执。更新时同时交接本文件、`handoff.md` 和 `collection-audit.md`。

## 2026-12-01 通用知识出处与备注

该节点发行 `0.1.36-20261201-162215-1529baf46a56`。Vue 构建及 38 项后端测试通过，当时的回退发行是 `0.1.36-20261201-154848-6ac5f3434a12`。[采集工作台](http://192.168.3.27:18085/)

审核和同步都校验业务输出。标题、医学正文和参考文献使用跨医院通用的专业表述，出处保留经核对的发布机构和题录。原始网站、公司发布的原件、采集过程及内部审核备注保存在采集端。PDF 业务记录继续保留摘要和可点击的原件链接，公司发布的 PDF 需先换用与稿件相符的权威原件。

原件来自公司或发布机构无法确认时，在稿件的「出处补充」逐行登记权威机构《题名》及 DOI 或原文网址。审核者核对证据与检验检查范围的对应关系。4.23 接收规范题录和 DOI，原发布地址保存在采集端。

同步新增使用采集端事件和业务 ID 保存回执。`CREATE_RECEIVED` 表示已经收到 4.23 返回的业务 ID，重试时按这个 ID 回读。`POSTING` 且业务 ID 为空表示要核对 4.23 保存日志及同类同名记录。确认无匹配记录后通过「登记复核结果」重新排队。采集标识和 DOI 均通过采集端记录追溯。

历史出处清理通过管理员的 `/api/knowledge/{id}/metadata-revision` 创建修订稿，再走差异、审批、同步和版本回读。清理限定已分类、停用、未发布、未锁定且能证明为采集系统首建的业务 ID。缺失权威证据的历史记录只清除遗留出处，保持停用并登记在待补证据清单。

本次批次证据目录为 3.27 的 `/zoesoft/med-collect/operations/manuals-supplement-20261130/business-source-20261201/`。`before.json` 为写入前快照，`receipts/` 保存逐条差异和版本，`final-readback.json` 保存独立回读，`authority-review-needed.json` 保存待补证据清单。批次依据逐条回执恢复。停止后先核对同步失败记录和 4.23 当前状态，再用原账号会话续跑父目录 `repair_business_metadata.py`。继续核验证据后支持逐条修订，不进行批量替换机构名称。[开发交接](handoff.md#节点-40--423-通用知识出处与备注)

逐条补证和已核出处恢复后，以 `authority-review-remaining.json` 为当前待补名单。七条已完成的出处修订及业务版本见 `verified-authority-revisions/summary.json`。删除状态使用 4.23 知识列表接口按业务 ID 和 `validFlag=-1` 核对。

## 2026-11-30 说明书补采运行记录

3.27 当时发行 `0.1.36-20261130-182646-426bb8da95dc`。本次发行修正了 PDF 元数据中的作者邮箱进入业务出处，以及出处机构和题名重复的问题。构建完成后通过 37 项后端测试，重新构建 Vue 静态资源并验证 Docker 健康检查及 CSRF 接口。上一发行指针为 `0.1.36-20261130-103926-0384b03a3d21`。

原件保存在现网 Docker 原件卷，Oracle 记录采集来源、指纹、路径和审核结果。经核对的公开来源域名通过 `add_verified_hosts.sh` 追加到 `/zoesoft/med-collect/config/app.env` 的 `MEDCOLLECT_MANUAL_SOURCE_HOSTS`。配置备份、各批写入记录和回读报告位于 `/zoesoft/med-collect/operations/manuals-supplement-20261130/`。

补采脚本先从现网字典和 4.23 关系接口查询匹配，再准备原件和知识稿件。审核通过的 `CREATE` 通过采集端同步并独立回读。2026-11-30 全量复读完成，新增 217 份，累计 401 份。`summary.json` 记录业务预览、原件指纹、版本及排除原因，`final-native-readback.json` 记录 4.23 的独立复读。`excluded-candidates.json` 记录三个退出同步的候选。查重、预审和提交分别更新稿件版本，提交时读取最新版本。原件发布方的采集地址保存在采集端，4.23 仅保留可读出处和适用的 PDF 附件链接。

字典已关联旧总项时，逐条回读旧资料并记录其正文缺少的专项检查范围。符合新增条件的稿件在清单中附上旧记录 ID 和内容指纹。脚本在提交前核对原关联和原记录，并在写入后同时回读新关联及原关联。关系集合、原内容或原状态有变化时回执停止计数。[说明书交接](handoff.md#节点-38--缺项说明书补采及-423-回读)

## 2026-11-30 原文复核修订与既有 PDF 显示名

原文复核上线使用发行 `0.1.36-20261130-103926-0384b03a3d21`，JAR SHA-256 为 `0384b03a3d21867317a18e21753e02209ff4803347f389d1a1bd93936128d987`。当时容器健康，36 项后端测试通过。JAR 包含 Vue 入口和前端资源，Oracle 表、Compose 配置及原件目录沿用当时的配置。[采集工作台](http://192.168.3.27:18085/)

需要纠正类别时，管理员通过 `POST /api/knowledge/{id}/guide-revision` 提交当前稿件 `revision` 和指南 `knowledgeClass`。仅接受采集系统首建、有效、停用、未发布、未锁定且没有检查项目字典的检查类 PDF。修订稿需要核对真实 ICD-10 项、目标类别、同名或同 DOI 记录、相似业务知识和 PDF 指纹。已绑定的业务 ID 进入审核差异，审核通过后在该 ID 写入新版本。

非 PDF 的检验检查说明书可以通过 `POST /api/knowledge/{id}/content-revision` 创建核对原文后的完整修订，传入当前稿件 `revision`。审核差异逐项展示将清空的旧字段，显示相似业务记录供审核。原件、稿件和上一个业务版本可以追溯。普通版本修订与上述管理员操作使用同一审核及发布流程。

修订已有 PDF 时，如果业务附件与采集原件的 SHA-256 一致，差异预览和同步支持恢复原件的可读中文链接名，保留原有附件路径。可在同步回执和版本记录中核对修订前后正文、字典和 PDF 指纹。

逐条复核的核验清单 `source-review-result.json` 和独立复读结果 `source-review-live-verification.json` 位于 `/zoesoft/med-collect/operations/source-review-20261130/tmp/review-20261130/`。351 条处置完成，复读结果为 351/351。历史基线与按来源的指纹核验见上一批目录 `/zoesoft/med-collect/operations/knowledge-verification-20261130/`。[开发交接](handoff.md#节点-37--逐份原文复核与已有业务知识修订)

## 2026-11-30 0.1.34 知识回读与批量核验

历史发行 `0.1.34-20261130-094755-f1988d7ffd70` 的 JAR SHA-256 为 `f1988d7ffd70135800a48a32c73d49c175c1a25eb1e8c41cd890be84e8d14453`。Vue 生产构建与 Spring Boot 的 34 项测试通过，沿用现有 Oracle 表和原件目录。该次回退发行是 `0.1.33-20261130-091432-48251e12cc4f`。[采集工作台](http://192.168.3.27:18085/)

在「知识审核管理」打开已同步稿件，点击「核验 4.23 当前内容」。回执读取业务来源、模板栏目、关联字典、类别、标题、摘要、启用和发布状态。业务正文和关联优先与该稿件的同步版本快照比较，早期记录使用已审核查重结果或采集稿。采集端原件与 4.23 的 PDF 分别检查 SHA-256。待复核事项会列出正文网址、重复摘要、说明书字段不足等情况。检验检查说明书在提交、批准和首次写入前检查完整度。

批量核验脚本已经安装到服务器部署目录。脚本读取活动库中每个业务 ID 的最新已同步稿件，按业务 ID 去重。运行时使用工作台账号，服务器接口回读业务记录并刷新采集端发布状态缓存。

~~~bash
cd /zoesoft/med-collect
umask 027
python3 verify_knowledge.py --base http://192.168.3.27:18085 \
  --report operations/knowledge-verification-20261130/verification.json
~~~

`--workers` 默认为 2，最高为 4。JSON 中的 `records` 按业务 ID 列出回执、差异和待复核事项；接口读取失败的记录会保留错误并让命令返回非零。首批对照与版本快照存放在 `/zoesoft/med-collect/operations/knowledge-verification-20261130/`。[核验结果](collection-audit.md#2026-11-30-批量核验与骨髓瘤检验知识修订)

## 2026-11-30 0.1.33 来源差异核验

发行 `0.1.33-20261130-091432-48251e12cc4f` 已部署至 `192.168.3.27:18085`，JAR SHA-256 为 `48251e12cc4fc3b6969c39a7e97a1c1991af4668bc6f865ebd8463a276b0f83e`。上线时容器为 `healthy`，容器标签中的 JAR 指纹与构建包一致。当时的回退发行是 `0.1.32-20261129-001839-e6b518c612e1`，本版无 Oracle changeset。

本版让查重差异对比业务来源机构字段；来源变化会显示为 `UPDATE` 并进入审批。前端生产构建及 34 项后端测试通过。上线后对两条采集端首建的 FISH 业务 ID 执行第 2 版来源修正，来源字段改为“艾迪康医学检验中心”，出处栏删除 URL。4.23 回读确认类别、标题、摘要及字典关联保留，业务仍停用且未发布。详细稿件和版本 ID 见[交接节点 35](handoff.md#节点-35--艾迪康来源修正与-0133-上线)。

## 2026-11-29 DOI 留存与指南质量修复

现网发行 `0.1.32-20261129-001839-e6b518c612e1` 已部署至 `192.168.3.27:18085`，JAR SHA-256 为 `e6b518c612e142f0fa96fa59fc390f1a2084ec4af387e3b284b40d3a9fdfccf2`，容器 healthy。当前回退发行 `0.1.31-20261129-000729-0720bc42d578`。完整构建通过 33 项后端测试，前端生产构建通过。容器内 JAR SHA-256 与上传值相同，首页和 CSRF 接口均返回 200。本版无 Oracle schema changeset。

0.1.32 的出处清理会先保护 DOI token，再移除正文中的网址。通过该版按采集系统首建业务 ID 修复儿童分化型甲状腺癌共识和甲状腺指南第二版的 DOI，版本均更新至 2，类别、标题、摘要、PDF 回读通过。0.1.31 仅为管理员增加移除未提交且未关联业务 ID 的 DRAFT 知识接口及详情操作。四份临床指南旧 `8-2` 错误 DRAFT 已移除，四份材料原件仍保留。逐条业务 ID 和回执见[交接节点 34](handoff.md#节点-34--公开-pdf-指南质量纠正与同步回读)。

## 2026-11-29 0.1.31 单稿清理入口

历史发行 `0.1.31-20261129-000729-0720bc42d578` 新增管理员移除未提交知识草稿功能。只有 `DRAFT` 且没有业务 ID、同步状态、更新目标或版本记录时允许删除，删除原因写入关联原件事件，原件和同资料其他知识稿保留。当前 0.1.32 沿用此保护条件。

## 2026-11-28 PDF 指南查重与相似提示发行

历史发行 `0.1.29-20261128-232946-59acbf11e283` 的 JAR SHA-256 为 `59acbf11e28350e25e59ca4163b549955b290a8cebbf18945c0db50ffd2215cb`，后续已由 `0.1.30`、`0.1.31`、`0.1.32` 取代。当前与回退版本始终以服务器 `release.env` 和 `previous.env` 为准。没有 Oracle schema changeset。

此发行对共享中文病名长前缀的指南标题显示同类资料提示，避免只因具体检查技术或版本年份不同而漏掉相似指南。`laiyuan` 中的 DOI 继续用于文献查重，PDF 的 CNKI 下载/索引标记不会混入学会机构题录。它初次重新查重发现 CXCR4 共识 6 条同类知识，随后由授权审核新增为独立采集知识；最终回执见节点 34。

部署后日志中 Docker 提示 legacy builder 即将弃用，这是服务器发行镜像构建器提示；本次镜像、上传 JAR 校验、健康检查均成功。后续接手依[交接节点 34](handoff.md#节点-34--公开-pdf-指南质量纠正与相似业务核对)继续核对候选、其余三份稿件和旧错误类别稿。

## 2026-11-28 PDF 指南查重修复发行

准备发行 `0.1.28`。本次业务侧写入尚未执行，目标仅是发布查重修复和 PDF 书目改进。0.1.27 为回退发行，JAR SHA-256 `40fbcbee9731f425727897a2271a434cba11b8daa71529bfc31d3fb29f4f2eba`。0.1.28 摘要 `laiyuan` 的 DOI 参与 4.23 指南/书籍/期刊查重、差异审批及采集写入备注，解决 PDF 上传元数据缺 DOI 时的漏查；PDF 出处行不再把 `CNKI` 作为作者或发布机构显示。仍以业务子类、题名与匹配记录归属共同判定，原生业务记录只读保护继续生效。

发布后用真实待审指南的 DOI 做只读查重，确认未找到 DOI 精确目标时提示同类资料。四份 PDF 错误类别稿已按原件重建为临床指南并完成查重、审核和同步。最终回执已复制至服务器 `/zoesoft/med-collect/operations/cma-guidelines-quality-20261129/cma-four-guide-final-readback.json`，逐条记录见[交接节点 34](handoff.md#节点-34--公开-pdf-指南质量纠正与同步回读)。

## 2026-11-28 质量回写与发行交接

历史发行 `0.1.26-20261126-041819-3db511381a46` 的容器健康，JAR SHA-256 为 `3db511381a46ca244fc309f9fb32f238967b56eeb3cd3f27faac709d58f7fb4e`。该版本曾保存 `0.1.25-20261125-233239-d7c5803978e1` 为回退镜像。当前发行标识见本文件顶部及服务器的 `release.env`。

新版本把采集原件的机构来源写入 4.23 的独立来源字段，并将 PDF 的中文文件名与附件链接作为可读原件引用。部署后重新解析并审核更新了 11 条中华医学会核医学分会指南，均按采集系统首建业务 ID 更新。逐条回读确认业务类别、标题、摘要、PDF 附件和来源机构匹配，摘要未包含来源 URL，业务启用与发布状态仍为 `0/0`。稿件、业务 ID、摘要与回读字段保存在服务器 `/zoesoft/med-collect/operations/manuals-recheck-20261124/cma-source-final-readback.json`。详细清单见[交接节点 33](handoff.md#节点-33--0126-来源字段修复与质量回读)。

部署后检查首页、CSRF 与登录，并核对 11 条修订稿处于 `SYNCED / UPDATED`。本发行没有新增 Oracle schema changeset。

## 2026-11-25 指南补采交接

已通过现网 `0.1.25` 的正常采集和上传入口补采 11 份中国大陆学会指南。首次 URL 采集的通用 PDF 标题原件已按移除流程清理，再使用官方中文名称重新上传。11 份原文审核、模型解析、4.23 查重和新增同步均完成，业务端启用与发布状态保持 `0/0`。回执和逐条业务回读在 `/zoesoft/med-collect/operations/manuals-recheck-20261124/`。

本批没有新镜像，也没有数据库迁移。下一位 agent 处理时先查看 `cma-new-sync-results.json` 和 `cma-new-business-readback.json`，确认原件名称、摘要和附件回执，再继续剩余 326 条质量复核。

## 部署配置

| 项目 | 配置 |
| --- | --- |
| 入口 | `MEDCOLLECT_PUBLISH_HOST` 指定的地址，默认端口 18085 |
| 部署目录 | 本文以 `/zoesoft/med-collect` 为例 |
| 运行方式 | 以 Docker 26 和 Compose 2.27 验收，项目 `med-collect`，服务 `app` |
| 应用镜像 | `med-collect:<发行标识>`，由 `release.env` 指定 |
| 运行时 | Eclipse Temurin JRE 21，容器 UID/GID `10001:10001` |
| 应用配置 | `/zoesoft/med-collect/config/app.env`，`root:root`、`0600` |
| 数据库 | Oracle profile，从 `MEDCOLLECT_DB_URL`、`MEDCOLLECT_DB_USER` 和 `MEDCOLLECT_DB_PASSWORD` 取值 |
| 持久化 | 原件在 `/zoesoft/med-collect/state/originals`。Oracle 保存相对路径、摘要和业务记录 |
| 全网搜索 | Docker Compose 项目 `med-collect-search`，目录 `/zoesoft/searxng`。采集容器通过 `http://searxng:8080/search` 调用 |
| 启动与日志 | Docker 开机启动，容器策略 `unless-stopped`，日志保留 3 个文件，每个 10 MB |

`releases/` 每个发行保留 JAR、构建文件、摘要与镜像 ID，`images/` 保存经过校验的 Temurin 基础镜像包。现场发行标识与 SHA-256 以 `release.env` 和对应发行目录的 `SHA256SUMS` 为准。

服务器上的部署文档和交接记录为 `/zoesoft/med-collect/deployment.md` 与 `/zoesoft/med-collect/handoff.md`。

0.1.25 曾运行 `med-collect:0.1.25-20261125-233239-d7c5803978e1`，发行 JAR SHA-256 为 `d7c5803978e1edf0cc712399ca0619c19ad0e9926ee540b3566ba205b3edc7c0`。当前与回退发行标识以服务器 `release.env` 和 `previous.env` 为准。[3.27 医疗文献采集工作台](http://192.168.3.27:18085/)

0.1.25 为已同步且有采集系统首建回执的知识提供 AI 原件重解析入口。0.1.26 保留该流程并修复采集机构来源映射。解析只生成 DRAFT 修订稿，仍须经过字段复核、4.23 查重、差异审批和同步。近期已同步知识的质量修订与回执见[交接节点 30](handoff.md#节点-30--说明书质量复核续批)及[节点 33](handoff.md#节点-33--0126-来源字段修复与质量回读)。

2026-11-25 继续完成 4 份中国大陆学会或多机构 PDF 指南的质量修订。乳腺癌氟雌二醇 PET/CT、淋巴瘤 PET/CT 与 PET/MR、前列腺癌 PSMA PET、儿童神经母细胞瘤 123I-MIBG 均按原业务 ID 更新，4.23 回执的类别、标题、摘要和 PDF 均匹配，业务启用与发布保持 `0/0`。修订稿 ID 和原件校验和见[交接节点 31](handoff.md#节点-31--多机构检查指南质量修订)。当前基线为 63 条已更新、12 条归档、326 条待复核；已同步新增 401 条，活动原件为 389 条，若活动资料必须达到 400 条仍需补充 11 份合格大陆来源资料。线上仍运行 `0.1.25`，无需新镜像部署。

0.1.15 在审核详情的业务卡片标题旁回读并显示 4.23 启用状态，复用已保存的查重结果和 012 数据库结构。验收时打开带候选的待审稿，从工具栏进入业务对照，核对候选标题链接、启用状态及展开后的业务详情。批次清单及回读见交接节点 25。

## 0.1.14 原件移除与相似资料审核

- Liquibase 012 在 `MC_MATERIAL` 增加 `ARCHIVED_AT`、`ARCHIVED_BY`、`ARCHIVE_REASON`。管理员从原文详情移除已有审批或同步历史的资料时，应用调用 `POST /api/materials/{id}/archive`。原文、解析、审核列表与概览统计排除已移除资料，历史详情及同步回执作为只读记录保存。无保留依赖的原件仍走永久移除接口。
- 业务近似查询在同一类型和子类范围使用标题片段找候选，再按规范化标题比较。匹配相似资料时，审核人可明确确认新增，或填写原因选择「不予同步」。已保存的旧查重单可点击「重新查重」补查。同步准备写入前复核业务匹配，变化时回到待审。停用位置提示按 4.23 业务目录显示，停用由具备权限的审核人员在 4.23 办理。
- 原件预览、下载和新绑定的业务附件统一采用可读文件名。优先取原文中文题名或已有中文知识标题，沿用实际文件格式后缀。原件卷路径及实际文件指纹用于恢复核验。
- 发布验收应核对移除记录从活动列表消失且历史回执仍可读，核实 PDF、HTML 的文件链接和下载名，检查旧查重补查和不予同步状态。已有归档或不予同步记录的 Oracle schema 须使用支持这两项状态的 0.1.14 或后续发行恢复。

## 0.1.12 至 0.1.13 升级验收

1. 使用原有 Oracle、文件卷、会话及业务账号配置部署新镜像。0.1.12 的迁移 010 增加发布状态回读、解析执行记录与任务资料类型。0.1.13 的迁移 011 为 `MC_PARSE_ATTEMPT` 增加可空的 `TYPE_CODE` 和 `CLASS_CODE`。旧原文和已生成知识可直接打开，上一发行可以读取升级后的数据库。
2. 从「静态知识解析」选择一份已完成的 PDF，点击「查看解析结果」，打开其中一条知识。离开菜单、刷新页面并重新打开，核对知识 ID、更新时间、结果数量相同。列表和查看只发 GET 请求。页面上明确选择解析时，`POST /api/materials/{id}/drafts` 携带 `reuseExisting: true`。同原文、类型和子类返回已有稿件，同时发起的同模板解析只允许一个进入模型处理。
3. 在桌面、平板和手机宽度核对八个菜单、概览的四个入口及「知识采集管理」的创建者。滚动来源和分类表到最右，操作与使用数应可完整阅读。审核前检查正文、知识出处、采集来源、目标类别和差异。已同步原稿的修订进入人工待审，按原业务 ID 更新仍须审核。
4. 现场核验和分批处理记录在 `/zoesoft/med-collect/operations/manuals-mainland-20261124/prototype-0.1.12/`。其中 `before.json` 保存变更前快照，`draft-checks/` 按原稿 ID 保存核验结果，`after.json` 用于对比。回退应用时保留 Oracle 迁移、原件及已有审核记录。

## 说明书来源与资料移除

业务新增来源迁移为 `009-sync-origin.xml`。说明书来源与原件移除沿用 `008-material-removal.sql`。

1. `config/app.env` 中的 `MEDCOLLECT_MANUAL_SOURCE_HOSTS` 配置已核实的发布机构主机，以逗号分隔。现场值为 `jyk.eraweb.cn,www.adicon.com.cn,www.greatmaster.cn,www.gdghospital.org.cn,chinanm.cma.org.cn`。新增来源时先核对机构所在地、原始编写者、发布页和附件。将机构登记在批次清单中，并把实际使用的发布及附件主机加入配置后重建容器。应用按主机完整名称核验来源及重定向地址，在检验和检查说明书建稿、提交、查重、审批和发起同步时生效。
2. 管理员在「文献原文管理」打开原件详情，选择「移除这份资料」，填写原因并确认。已审批、发生过同步、已有业务版本或仍被其他待审稿引用的原件受保护。已移除的原件不可再次按相同指纹采入。删除时同步处理本地草稿、分类和任务结果关联，执行历史保留移除标志。
3. Oracle 的 `MC_REMOVED_MATERIAL` 保存移除指纹及文件清理状态。文件在数据库提交后删除。若磁盘暂时不可用，后台每分钟重试。查询 `SELECT COUNT(*) FROM mc_removed_material WHERE pending_path IS NOT NULL` 可检查积压。本批已确认积压为 0。历史回执位于 `operations/manuals-mainland-20261124/`，该目录权限为 `0750`。
4. 在该批尚处于人工待审状态时，可在上述目录运行 `python3 readback.py`，输入采集工作台账号，通过正式 API 和原件卷复验摘要、PDF 页数、类型、字典及待审状态。审核员开始办理后，可按清单中的稿件 ID 查看新状态及同步版本记录。旧采集包已清除移出范围的原件，旧审核首页指向当前清单。

## 大批量网址采集

批量网址采集从 0.1.8 起支持分批提交和回执续跑，现网发行标识见上节。

将公开原件网址逐行写进 UTF-8 文本。在部署目录运行下面的命令。工具使用 Python 3 标准库，交互式读取采集账号和密码。更换来源列表或批大小时使用新的回执文件。

~~~bash
cd /zoesoft/med-collect
python3 collect_urls.py sources.txt --name 中文说明书 --plan
python3 collect_urls.py sources.txt --name 中文说明书 --base http://192.168.3.27:18085 --report collection-receipt.json
~~~

同一来源列表内自动去重，每个任务最多 100 个网址。可用 `--batch-size` 调小每批数量。中断后重跑第二条命令会恢复已有任务和执行记录。回执列有每个网址的执行状态及原件 ID，`missingOriginals` 给出仍需补采的地址。可把这些地址写入另一份列表再次采集。工具只办理原件采集。

来源短暂超时或返回 408、429、502、503、504 时，采集端最多重试一次。服务端要求等待超过两秒的请求保留失败回执，可稍后重跑。模型分析 PDF 时始终请求中文摘要；扩展字段为空时仍会提取摘要。模型输出了无效 JSON 或空摘要时，会携带同一段原文再请求一次。连续失败可从原件详情重新解析。

正式批次的文件位于 `/zoesoft/med-collect/operations/manuals-net400-20261124/`。将 `review.html` 下载到可访问内网的工作机打开，即可按项目、字典编码和来源筛选，进入真实待审稿。原件由 `/zoesoft/med-collect/state/originals/` 持久化。交接包中的 `audited-creates.json`、`oracle-readback.json` 和 `native-readback.json` 分别保存逐份复核、Oracle 核验和业务字典回读结果。

在 3.27 的该批次目录运行 `python3 readback.py` 可重新核验审批前快照。已有稿件进入人工审核或同步阶段时，应以稿件详情的最新状态、业务主键和版本回执核对。[说明书验收](collection-audit.md#2026-11-24-拟新增说明书逐份复验)

## 首次安装与账号

SSH 使用运维方登记的主机指纹。管理员和可选的审核员在首次部署时从启动配置导入 Oracle，之后可在「用户管理」维护账号。

首次部署按 README 的变量表准备 `config/app.env`，将 `deploy/compose.yaml` 放在部署目录。用 `10001:10001` 创建 `state/`，再将首个发行所用的镜像标签和发布地址写入 `release.env`。例如 `MEDCOLLECT_IMAGE=med-collect:<发行标识>` 和 `MEDCOLLECT_PUBLISH_HOST=127.0.0.1`，端口可用 `MEDCOLLECT_PUBLISH_PORT` 调整。[变量与构建说明](../README.md#oracle-与内网运行)

## 状态检查与配置

在有 Docker 权限的服务器终端执行。将检查地址替换为 `release.env` 中设置的发布地址。

~~~bash
cd /zoesoft/med-collect
docker compose --env-file release.env ps
docker compose --env-file release.env logs --tail 80 app
base_url=http://127.0.0.1:18085
curl --noproxy '*' -fsS -o /dev/null -w '%{http_code}\n' "$base_url/"
curl --noproxy '*' -fsS -o /dev/null -w '%{http_code}\n' "$base_url/api/csrf"
~~~

预期状态为 `running` 且 `healthy`，两个接口均返回 `200`。登录后复核已同步样本的类别、摘要、业务主键和 PDF 原件。管理员在「系统设置」运行模型测试和 4.23 连接测试。[PDF 验收记录](handoff.md#节点-6--真实-pdf-验收)

环境变量含义见仓库 README 的「Oracle 与内网运行」。在 `config/app.env` 维护应用变量。Compose 以 `KEY=value` 读取，含空格或美元符号的值用单引号。更新配置时保留原 `MEDCOLLECT_SETTINGS_KEY`，以解密 Oracle 中已保存的模型 API 密钥。容器监听地址和端口由 `compose.yaml` 管理。配置修改后重建容器以应用环境变量。

~~~bash
cd /zoesoft/med-collect
docker compose --env-file release.env config --quiet
docker compose --env-file release.env up -d --force-recreate --wait --wait-timeout 60 app
~~~

如启动失败，先检查 Compose 日志中的 Oracle 连接和 Liquibase 信息。4.23 调用失败时核对容器出网、业务账号及证书指纹。全网搜索连接和原文下载均依赖服务器出网。

账号保存在 Oracle 的 `MC_USER_ACCOUNT`。注册账号默认使用审核员角色。管理员可新建、启用、停用、调整角色及重置密码。停用、角色变更和密码重置会让该账号的现有会话失效。初始化完成后，应用从数据库读取账号与权限。

迁移时曾发现容器健康检查通过后，首次登录仍因宿主机熵不足而阻塞。Dockerfile 通过 `-Djava.security.egd=file:/dev/urandom` 指定 JVM 随机种子源。更换基础镜像或启动参数后，从新容器启动开始重新验证首次登录。[OpenJDK 21 随机种子配置](https://github.com/openjdk/jdk21u/blob/master/src/java.base/share/conf/security/java.security#L116-L155)

## 说明书知识质量

0.1.16 起，业务正文中的“来源”栏目仅保存可读题录信息，不再包含采集地址。原始来源网址、抓取地址和文件指纹继续保存在采集原文记录。来源机构名称缺失或只有网站域名时，4.23 的来源标记使用“医疗文献采集”。PDF 原件仍单独绑定，参考文献栏以中文或可读文件名显示链接。0.1.17 增加跨医院通用表述规则。0.1.18 要求模型把拟写内容判定为 GENERAL、LOCAL_ONLY 或 INSUFFICIENT。0.1.19 允许医院网页作为通用医学用途的证据，但要求剔除本院参数和流程；证据不足时不生成同步稿。

检验与检查说明书送审前执行完整度校验。摘要至少 80 个有效字符；检验稿还要有标本采集和足够的临床意义，检查稿还要有临床意义或适应症，以及检查方法、过程、部位或准备信息。摘要与模板字段重复时不能送审。模型按 4.23 模板抽取 HTML、DOCX 等非 PDF 原件的结构化字段，并明确不得从常识补齐原件未提供的信息。所有 PDF 知识正文只保存摘要和出处，原始 PDF 作为附件，参考链接使用可读文件名。

0.1.21 发行 `0.1.21-20261125-213748-f6079b7c4668` 已部署到 3.27。已用采集端首建业务 ID 回归验证 PDF 修订会在差异页列出并删除旧结构化字段，且不改摘要、类别、附件或业务端启用/发布状态。0.1.22 进一步限制 PDF 的业务保存正文只生成摘要和来源，原件链接由附件绑定后补入参考文献栏。0.1.23 更新多院通用表述，说明本地参数由实施机构依据本地验证流程确定，发行号为 `0.1.23-20261125-220355-eb0badfe9cfc`。0.1.24 增加采集系统首建知识的原件重解析接口 `POST /api/knowledge/{id}/reparse`，生成同业务 ID 的修订稿，保留既有关联，并沿用提交审核、查重差异和同步流程。

校验失败的稿件仍可编辑并保留原件，但不能进入同步审核。审核人应以发布机构原文补齐信息；来源内容不足、只有网页导航或宣传性短句时，应补采官方说明书或移除活动稿件。

现有批次不会被新校验自动重写。对已同步的采集新增，先用原件重新生成解析稿，再按 DOI、类别、标题和字典核对 4.23 最新版本。只有能够证明业务记录由采集系统首建的 ID 才允许按原 ID 更新。业务端启用和发布状态由原生工作流管理。

## 知识同步查重与版本记录

在「知识审核管理」打开待审稿，点击「核对重复与相似资料」，核对目标知识及字段对照。指南、书籍、期刊在所选类型和子类内以 DOI 或规范化标题匹配。疾病、检验等结构化知识按业务知识标题匹配，同篇论文可为不同知识提供依据。多个候选由审核人选择。名称有差异时可以查询同类型和子类的业务知识并指定目标，人工指定保留业务标题并显示字段差异。查重结果和审批绑定到当前稿件修订号。

| 查重结果 | 审核通过后的处理 |
| --- | --- |
| 无匹配 | 同步前再次查重，仍无匹配时新增业务记录 |
| 内容一致 | 登记跳过，关联原业务主键 |
| 内容有变化，原 ID 有采集系统新增回执 | 展示字段、字典和 PDF 差异，人工审批后复核业务记录，沿用原 ID 更新并登记版本 |
| 内容有变化，原 ID 无采集系统新增回执 | 归入「业务原有 · 仅对照」，保留原件、业务链接和差异供查阅 |

4.23 的查询接口返回正文，DOI 可能出现在来源网址、模板字段或备注。接口未提供独立 DOI 过滤。采集系统分页核对同类候选，每次最多 30 页，每页 50 项。若范围超限，页面会提示缩小子类。相同字节的 PDF 沿用已有附件。更新后的 PDF 作为新附件绑定，已存在的文件及参考文献条目保留。

由采集系统首建的业务知识可通过「发起新版本」编辑和重新提交审核。「版本记录」按业务主键显示采集系统记录的版本号、审核人、同步时间、前后快照和差异。Oracle 迁移 `006-knowledge-sync.sql` 新增审核快照、版本记录和同步租约。采集版本号存于 `MC_SYNC_VERSION`，每个业务主键独立编号。

0.1.10 使用 `MC_SYNC_ORIGIN` 登记业务 ID、首建稿件 ID 和时间。新建请求回读核对后，来源登记和取得业务主键在同一事务提交。历史回填只接受与稿件业务 ID 一致的 `SYNC_CREATED` 事件或成功的 `CREATE` 版本。导入的业务资料、手选目标、DOI、标题和字典用于查重。匹配或登记跳过均不产生新增回执。审批、同步、附件续传和发起新版本均执行来源校验。

升级时停用旧应用实例，待进行中的同步结束后运行 Liquibase。迁移会撤回来源未经证实的待执行更新，保留旧差异和已发生的同步步骤，标记为 `REFERENCE_ONLY`，并清除该计划原有的审批凭据。已经完成的同步保留原有历史。可用以下查询核对回填来源与队列。

~~~sql
SELECT remote_id, knowledge_id, created_at FROM mc_sync_origin ORDER BY created_at;
SELECT status, COUNT(*) FROM mc_knowledge GROUP BY status ORDER BY status;
~~~

4.23 保存时可能按业务权限重置审核或发布状态，并停用已发布的知识。审核页提示这一影响，版本快照保存 4.23 回读到的实际状态，后续启用和发布按 4.23 业务流程处理。

写入前发现 4.23 记录在审核后变化时，稿件回到待审。重新查重并审核后再同步。响应中断时先查看采集端的业务主键和同步阶段，再续做缺失步骤。旧版发起的历史新增仍可按标题和原 `[MC:稿件ID]` 备注核对。新版的恢复入口见[通用知识出处与备注](#2026-12-01-通用知识出处与备注)。

0.1.4 上线前，Oracle 预演确认 5 项增量迁移。隔离容器从 4.23 只读查询已同步论文 `10.1371/journal.pone.0155677`，同内容及同 PDF 判定跳过，改摘要后命中原 ID 并显示摘要差异。9 项后端回归通过，覆盖审批约束、按 ID 写入与回读、恢复中断写入、PDF 新旧附件和历史快照。生产验收使用只读的知识与原件接口。[版本验收交接](handoff.md#节点-13--同步前查重与知识版本)

## SearXNG 全网搜索

SearXNG 独立部署在 `/zoesoft/searxng`，使用 `med-collect_default` Docker 网络。8080 只在容器网络内使用。仓库的 `deploy/searxng/compose.yaml` 和 `deploy/searxng/settings.yml` 分别对应服务端的 `compose.yaml` 和 `config/settings.yml`。运行用户为 `977:977`，配置目录只读挂载，缓存写在 `cache/`。`runtime.env` 保存生成的 `SEARXNG_SECRET`，权限为 `0600`。[SearXNG 容器安装与配置](https://docs.searxng.org/admin/installation-docker.html)

现网镜像版本为 `2026.11.23-a7163d091`，本地标签为 `med-collect-searxng:c9ea2372a7f1`。官方 Linux amd64 清单记录在 `images/upstream.ref`，镜像 ID 记录在 `images/image.id`。服务器拉取镜像层时遇到证书校验失败，本次在构建机核验官方清单、镜像配置和各层 SHA-256 后导入。恢复现版可使用现有离线包。

~~~bash
cd /zoesoft/searxng
(cd images && sha256sum -c SHA256SUMS && docker load -i searxng-amd64-c9ea2372a7f1.tar)
test "$(docker image inspect --format '{{.Id}}' med-collect-searxng:c9ea2372a7f1)" = "$(cat images/image.id)"
docker network inspect med-collect_default --format '{{.Name}}'
docker compose --env-file release.env config --quiet
docker compose --env-file release.env up -d --wait --wait-timeout 90 searxng
docker compose --env-file release.env ps
~~~

全新恢复时先启动采集项目，建立 `med-collect_default` 网络，再启动 SearXNG。创建 `config/` 和 `cache/`，所有者设为 `977:977`，目录权限设为 `0750`。复制仓库配置，将 `config/settings.yml` 的所有者设为 `977:977`，权限设为 `0440`。设置 `release.env` 中的 `SEARXNG_IMAGE`。缺少 `runtime.env` 时，在部署目录以 root 执行 `(umask 077; printf 'SEARXNG_SECRET=%s\n' "$(openssl rand -hex 32)" > runtime.env)`。

若需要停止并移除两个项目的容器，先对 SearXNG 执行 `down`。单独更新 SearXNG 时，保留 `runtime.env`，将核验后的新镜像标签写入 `release.env`，再启动并执行下面的查询。更新 `config/settings.yml` 后重建 SearXNG 容器以加载配置。

采集端 `/zoesoft/med-collect/config/app.env` 的 `MEDCOLLECT_SEARX_URL` 为 `http://searxng:8080/search`，`MEDCOLLECT_PRIVATE_SOURCE_HOSTS` 包含 `searxng`。初次接入时把该主机名追加至原有允许名单，保存后按「状态检查与配置」重建采集容器。回退接入时清空 `MEDCOLLECT_SEARX_URL`，移除名单中的 `searxng`，再重建采集容器。

~~~bash
docker exec med-collect-app-1 curl --noproxy '*' -fsS http://searxng:8080/healthz
docker exec med-collect-app-1 curl --noproxy '*' -fsSG --max-time 18 http://searxng:8080/search \
    --data-urlencode 'format=json' \
    --data-urlencode 'q=home blood pressure monitoring hypertension PLOS ONE' |
    python3 -c 'import json,sys; d=json.load(sys.stdin); print(len(d["results"]), d["unresponsive_engines"])'
~~~

在「知识采集管理」用管理员账号打开「全网搜索」，选择先搜索、再选择结果采集。搜索得到候选后选一条公开全文，检查采集回执关联到该次搜索，原文可下载，并保留在待审状态。`unresponsive_engines` 可用于定位出网失败的上游，候选需要能访问发布页或合法公开的原件地址。[SearXNG Search API](https://docs.searxng.org/dev/search_api.html)

当前启用 Bing、ChinaSo 和 Crossref。验收关键词从 Bing 和 Crossref 返回结果，论文候选来自 Crossref。为保留发布方网址，SearXNG 关闭了默认的 DOI 网址改写。SearXNG 内的 Europe PMC 和 PubMed 因现场上游请求超时暂停启用。采集系统的独立 Europe PMC 检索模式沿用原有配置。

生产验收保存了 20 条候选，选中一篇 PLOS ONE 公开论文并新增 1 份 HTML 全文，采集失败数为 0。下载文件和服务器原件的 SHA-256 一致。[选采验收交接](handoff.md#节点-12--searxng-部署与现网选采)

## 原件存储与备份

`/zoesoft/med-collect/state/originals` 对应容器的 `/var/lib/med-collect/originals`，由 UID/GID `10001:10001` 写入。PDF、HTML、DOCX、TXT、CSV、XLS、XLSX 和文献检索元数据均以文件保存。需要提取文本的资料在同一子目录有 `extracted.txt`。Oracle 的 `MC_ORIGINAL.ORIGINAL_PATH` 为相对路径，`MC_MATERIAL.SOURCE_ABSTRACT` 保存源摘要。可按文件名或资料 ID 查询路径。

~~~sql
SELECT m.id, m.file_name, m.format_code, m.size_bytes, m.sha256, o.original_path
FROM mc_material m JOIN mc_original o ON o.material_id = m.id
ORDER BY m.captured_at DESC;
~~~

连接同一 Oracle schema 的实例须挂载同一份原件目录。备份和恢复时，将同一时间点的 Oracle 数据和原件目录配套保存。恢复后核对 `ORIGINAL_PATH` 对应的文件存在，字节数和 SHA-256 与 `MC_MATERIAL` 一致，并通过应用预览原件。

升级旧数据库时，可先用 `SPRING_LIQUIBASE_CONTEXTS=file-storage-verify` 运行试迁容器，使用正式的原件目录并关闭调度和同步写入。试迁中核对服务器文件和 API 回读。正式切换时停止旧版实例，用默认的 `file-storage-cutover` 上下文重新检查原件并清理原件 BLOB 和提取文本 CLOB。[Liquibase 自定义迁移](https://docs.liquibase.com/reference-guide/customchange)

## 发布新版本

### 1. 构建、校验并上传

在构建机仓库根目录使用 Java 21、Node.js 22.12+ 和 pnpm 11。若 POM 版本变化，调整 `$version`。应用涉及新 Liquibase changeset 时，在上线前核对上一应用版本与迁移后的 Oracle schema 的兼容性。

~~~powershell
pnpm --dir web install --frozen-lockfile
if ($LASTEXITCODE -ne 0) { throw '安装前端依赖失败' }
pnpm --dir web build
if ($LASTEXITCODE -ne 0) { throw '前端构建失败' }
mvn -f backend/pom.xml clean verify
if ($LASTEXITCODE -ne 0) { throw '后端构建或测试失败' }

$version = '0.1.36'
$artifact = (Resolve-Path "backend/target/med-collect-$version.jar").Path
$sha = (Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash.ToLowerInvariant()
$release = '{0}-{1}-{2}' -f $version, (Get-Date -Format 'yyyyMMdd-HHmmss'), $sha.Substring(0, 12)
$target = Read-Host '部署 SSH 地址，例如 deploy@medcollect.example.org'
$releaseDir = "/zoesoft/med-collect/releases/$release"

ssh $target "mkdir -m 0750 -- '$releaseDir'"
if ($LASTEXITCODE -ne 0) { throw '创建发行目录失败' }
scp $artifact ("{0}:{1}/med-collect.jar" -f $target, $releaseDir)
if ($LASTEXITCODE -ne 0) { throw '上传 JAR 失败' }
scp deploy/Dockerfile ("{0}:{1}/Dockerfile" -f $target, $releaseDir)
if ($LASTEXITCODE -ne 0) { throw '上传 Dockerfile 失败' }
ssh $target "printf '%s  med-collect.jar\n' '$sha' > '$releaseDir/SHA256SUMS'"
if ($LASTEXITCODE -ne 0) { throw '写入 SHA-256 校验文件失败' }
Write-Output $release
~~~

JAR 应包含 `BOOT-INF/classes/static/index.html` 和 Vue assets。应用镜像构建只读取对应的发行目录。若版本同时更新了仓库 `deploy/compose.yaml`，在服务器备份现用 Compose 文件，审阅差异后安装新版并用 `config --quiet` 校验。

### 2. 构建容器镜像并切换

在服务器 root 终端填入上一步输出的发行标识再执行。每个新版本使用独立镜像标签。切换成功后按「状态检查与配置」验收。启动失败保留日志和旧发行指针，按迁移兼容性选择恢复镜像。

~~~bash
(
    set -euo pipefail
    cd /zoesoft/med-collect
    release='<上一步输出的发行标识>'
    [[ $release =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]{0,79}$ ]]
    release_dir="$PWD/releases/$release"
    image="med-collect:$release"
    exec 9>.deploy.lock
    flock -w 30 9

    base_image=$(cat images/temurin-base.ref)
    if ! docker image inspect "$base_image" >/dev/null 2>&1; then
        (
            cd images
            sha256sum -c SHA256SUMS
            docker load -i eclipse-temurin-21-jre-jammy-04bcffe1d3d3.tar
        )
    fi
    test "$(docker image inspect --format '{{.Id}}' "$base_image")" = "$(cat images/temurin-image.id)"
    (cd "$release_dir" && sha256sum -c SHA256SUMS)
    jar_sha=$(cut -d ' ' -f 1 "$release_dir/SHA256SUMS")
    printf '%s\n' "$base_image" > "$release_dir/base-image.ref"
    cp images/temurin-upstream.ref "$release_dir/base-upstream.ref"
    DOCKER_BUILDKIT=0 docker build --pull=false --tag "$image" \
        --build-arg "TEMURIN_IMAGE=$base_image" --build-arg "JAR_SHA256=$jar_sha" "$release_dir"
    docker image inspect --format '{{.Id}}' "$image" > "$release_dir/image.id"

    next_env=$(mktemp "$PWD/.release.XXXXXX")
    backup_env=$(mktemp "$PWD/.previous.XXXXXX")
    trap 'rm -f -- "$next_env" "$backup_env"' EXIT
    sed "s|^MEDCOLLECT_IMAGE=.*$|MEDCOLLECT_IMAGE=$image|" release.env > "$next_env"
    grep -Fxq "MEDCOLLECT_IMAGE=$image" "$next_env"
    docker compose --env-file "$next_env" config --quiet

    cp -p release.env "$backup_env"
    if docker compose --env-file "$next_env" up -d --wait --wait-timeout 60 app; then
        mv -T "$backup_env" previous.env
        mv -T "$next_env" release.env
    else
        docker compose --env-file "$next_env" logs --tail 80 app || true
        exit 1
    fi
)
~~~

基础镜像取自 Eclipse Temurin 官方 Docker 仓库的 Linux amd64 清单。服务器直拉超时后，从构建机下载并核对清单、镜像配置和各层的 SHA-256，经 SSH 传至服务器。现网沿用 CentOS 7 上已验证的本地 Docker 构建方式。基础镜像更新时按摘要核验新镜像和 Java 版本，并在切换前用新镜像执行应用验收。[Temurin 容器镜像](https://adoptium.net/installation/containers/) · [Compose 启动与健康等待](https://docs.docker.com/reference/cli/docker/compose/up/)

## 0.1.7 写入 4.23 与回读

从正式页面按「文献原文管理 → 静态知识解析 → 知识审核管理」验收一次外部文献。审核人核对业务目标、自动匹配或指定的主键、摘要、关联字典、附件和差异，再完成人工审批。点击「同步至 4.23」后从「查看写入记录」打开业务知识。回执中的「核验 4.23 当前内容」会重新读取业务详情、有效附件和 PDF 字节，逐项显示类别、标题、摘要和原件的比对结果。已处理的旧版本也可回读，若业务端之后有新的修订，结果会反映当下差异。

- 新增使用 `/knowledge/save` 返回的 ID。变更使用同一保存接口并携带已审核的业务 ID。更新和附件引用补存均发送业务子类型、已有类别和应保留的字典关系。按 4.23 保存契约，省略关联参数可能清除原有关系。
- 业务端知识附件以目录和上传名确定物理路径。新 PDF 的上传名由稿件 ID 与文件 SHA-256 组成，界面显示的附件名保留原名。绑定前下载校验，完成前核对业务正文与原件。4.23 无法完整列出附件、文件无法读取或回读不符时，先核对异常回执。
- 业务端可能因正文更新触发自己的停用、重审或发布流程。查重与版本记录以实际业务主键为索引。历史上早于版本功能的新增由当时的执行事件识别，显示该笔新增的业务回执。
- 此次升级复用 0.1.6 的 Oracle schema 和原件卷。可先将同一镜像接入独立 H2，关闭调度与业务写入，用真实出版社 PDF、模型和 4.23 读接口验证拟新增和拟更新。正式验收应使用已有获批记录回读。回退 0.1.6 后先暂停业务写入，该版本处理字典和同名 PDF 的行为见核查记录。[出站同步核查](collection-audit.md#017-从文献到业务知识)

## 0.1.6 业务资料与文献选采

在「业务分类」点击「同步业务资料」。该操作只读访问业务端，向采集 Oracle 写入目录、提取模板和参数字典快照。启用采集调度时，应用启动后检查快照，此后每六小时检查更新。上游接口失败时保留上一次完整快照，页面显示同步时间及错误。更新在同一数据库事务内完成，按业务编码复用原分类 ID，保留本地分类和历史引用。已从业务系统移除的分类停用。已经人工通过或已同步的知识能按确定的业务类别补全原文归属，已有人工分类优先。

接手时先核对健康状态，再从「业务分类」检查来源标记和同步时间。使用采集账号查询 `GET /api/business-catalog`，核对当前授权类型、专科、病种、模板和参数字典数。「解析模板」可查看同步的字段和业务子类。ICD-10、药品、检验、检查等大字典按需搜索，保留 4.23 保存接口要求的 ID 或编码。新建和更新业务知识前再次核验已选值。业务账号权限变更后，管理员可手动同步。

在「知识采集管理 → 从 4.23 导入文献」选择期刊、指南或书籍，按标题或子类查询，打开任意结果查看来源、当前摘要和附件。选择一份原件或「仅采集来源和摘要」，点击「采集到原文库」产生执行回执。此入口取得的原件沿用同一服务器文件卷，新的资料进入原文核验队列。再次取得相同版本会返回重复回执，审核通过后才可回写知识。两个方向使用独立入口及会话权限。

Liquibase 的 `007-business-catalog.xml` 包含分类来源列、唯一索引和快照设置。正式切换时可先用同镜像的临时容器连接 Oracle，关闭采集调度和 4.23 写入，运行目录同步并核对既有资料。临时容器回读正式原件时，可将已存在的原件分片只读挂载在可写的临时根目录下。采集原件的演练使用单独数据库和可写原件卷。

回退到 0.1.5 前检查 `SELECT COUNT(*) FROM mc_task WHERE collection_mode='BUSINESS'`。0.1.5 无法识别业务文献来源任务。如果数量大于零，保留本版数据库并使用支持 BUSINESS 的修复镜像，或配合已验证的上线前数据库及文件备份整体恢复。旧版运行期间暂停分类维护。恢复新版后核对目录快照、任务回执和未完成的知识审核。

## 0.1.5 工作台验收与回滚

此版本使用现有 Oracle 表、原件卷和 4.23 接口。部署前分别构建 Vue 和 Spring Boot，核对 Vite 输出的资源标识已进入 JAR。使用生产 Oracle 预演时关闭调度及业务同步，使读取的原件目录与该 schema 对应。

发布后登录概览，依次检查任务、原文、解析、审核四张流程卡，并打开最近任务。切换专科后核对同一条件下的概览计数和列表总数。用已有 PDF 稿件验证「对照查看」，切换第 1 页和第 2 页，核对 `/api/materials/{id}/pdf-preview/{page}` 返回 `image/jpeg`。点击「打开 PDF」，核对原件预览响应的 `Content-Type: application/pdf`、`X-Frame-Options: SAMEORIGIN` 及原文件 SHA-256。用已同步稿件复验时只需查看，无需发起新版本或业务写入。

0.1.5 可按本文回滚命令切回 0.1.4。若已经创建结果上限超过 20 条的任务，0.1.4 的编辑表单只能保存至 20 条。首次上线时以服务器 `release.env`、`previous.env` 和该发行的 `SHA256SUMS` 定位可回退镜像。

## 回滚

`009` 已执行的数据库包含 `REFERENCE_ONLY` 及新增来源登记。使用支持该状态和来源保护的镜像前滚修复。0.1.9 及更早版本会把业务原有记录列为更新目标，且无法读取新状态。需要整体恢复旧数据库时，配套恢复对应时间点的原件，先关闭旧版对 4.23 的写入，恢复来源保护并验收后再开放写入。以下镜像切换命令仅用于已核对兼容性的版本组合。

`previous.env` 保存上一个镜像和发布地址。回滚到 0.1.3 前，待进行中的同步结束，在 `config/app.env` 设 `MEDCOLLECT_CDSS_SYNC_ENABLED=false`，避免旧版将新版修订稿按新增处理。保留 `006` 迁移的数据。重新部署支持版本更新的版本并核对未完成同步后，再启用业务写入。采集计划和原件读取可在回滚期间使用。核对兼容性后可在服务器执行以下命令，再做状态和功能验收。

~~~bash
(
    set -euo pipefail
    cd /zoesoft/med-collect
    exec 9>.deploy.lock
    flock -w 30 9
    test -f previous.env
    docker compose --env-file previous.env up -d --wait --wait-timeout 60 app
    cp -p previous.env release.env
)
~~~

应用回滚复用现有 Oracle 数据。涉及数据库兼容性的版本按对应迁移方案处理。

## 中国大陆说明书批次复验

Oracle 用户为 `ZYMEDCOLLECT`，原文元数据表 `MC_MATERIAL` 与新增来源表 `MC_SYNC_ORIGIN` 位于 `ZYMEDCOLLECT_TAB` 表空间。原件表 `MC_ORIGINAL.ORIGINAL_PATH` 存相对路径，宿主机根目录为 `/zoesoft/med-collect/state/originals/`。本批原件的文件路径为 `<原件ID前两位>/<原件ID>/original.html` 或 `original.pdf`。迁移或备份时同时保存 Oracle、原件目录和本批审核交接目录。

当前清单位于 `/zoesoft/med-collect/operations/manuals-mainland-20261124/`。复制 `review.html` 到内网审核终端即可打开独立清单，按「拟新增」或「业务原有 · 仅对照」筛选。打开稿件可查看原件和最新查重结果。源机构清单见 `publishers.json`，已核验的两组数据分别保存在 `audited-creates.json` 和 `protected-matches.json`。

在医学审批开始前，可在 3.27 执行以下只读复验。脚本提示输入现网采集账号和密码，检查 Oracle 应用返回的摘要和状态、官方文件指纹、服务器路径、业务项目和 PDF 预览。开始审批后，原报告用于对照当时状态，已批准或已同步的条目在工作台查看当前回执和版本。

~~~bash
cd /zoesoft/med-collect/operations/manuals-mainland-20261124
python3 readback.py
python3 make_review.py
~~~

本批 413 份拟新增稿从「知识审核管理」办理医学审核。183 份只读稿可核对业务原文与差异。现场的 `oracle-readback.json` 保存了本批原件、稿件状态、审批和业务来源核验结果，`protected-business-before.json`、`protected-business-after.json` 保存了 183 个业务 ID 的升级前后指纹。已获批的采集系统首建知识可从详情发起修订，完成后查看业务回执。[批次交接](handoff.md)
