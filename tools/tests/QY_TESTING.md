# QY V1 接入验证

格式依据是项目外的《清弈_QY与QYL格式开发接入规范_V1.md》。QYL 未接入。

`generate_qy_fixtures.py` 用 Python 3.14 的 `struct` 和标准库 `compression.zstd`
独立生成固定宽度小端数据与真实压缩文件，不调用应用编解码器。
`fixtures/qy` 内的 `.raw` 是对应 `.qy` 的解压内容，用来核对字段顺序与 Option 编码。

样本包括：

- `empty`：空标题、标准开局 None、仅根节点、注释 None。
- `branches`：非拓扑节点下标、多分支和嵌套变招、中文/emoji/HTML、Some 空字符串、未知结果和性质、最大 unsigned 日期、ECCO、黑方立场。
- `black_start`：两字段 FEN、黑先行、自定义开局标记、根注释 Some 空字符串。
- `tieweijun_opening.qy` / `.xqf`：用户提供的《铁蔚军后手布局（一然自写谱）》原始配对文件，未修改文件内容。QY 压缩 201,863 字节，解压 674,305 字节，共 31,161 节点、72 手主线，最大路径深度 344、分支嵌套深度 7、481 个分支点。此样本真实复现旧 20,000 节点限制，独立生成样本脚本不会覆盖它。

真实样本 SHA-256：

- QY：`63cf0996fd01a2033917355804ba45fe59c3117711fcb17a084156dab59e42c3`
- XQF：`86db42014cab8b8079a74fda0fba93b6eec3a479b5c8a2903ea0c3dad0c0aa11`

`QyManualCodecChecks.java` 是独立 JVM 测试入口，包名为
`com.tyl.xiangqi.ndxq.core`，无 Android 依赖。需要应用的 core 源码，以及同版本
`com.github.luben:zstd-jni:1.5.7-6` 的 **JVM JAR**；Android 构建使用的是 `@aar`。
运行入口可接收样本目录路径，默认 `tools/tests/fixtures/qy`。
用例检查独立样本的逐字节二进制往返、压缩往返、树结构及元信息保真、
编辑注释、浏览分支后主线顺序、从其他格式新建 QY，以及损坏输入拒绝。

`QyLargeManualChecks.java` 用真实大谱验证完整读取、二进制往返、编辑模型往返、
逐字注释及来源元信息、编辑注释后另存。跨格式对比保留每个节点首个默认续着的意义，
将其余侧支作为无序多重集合比对：现有 XQF 解析路径在 143 个分支点的侧支顺序
与 QY 相反，但全部走法路径及默认续着相同。QY 自身往返仍严格检查全部兄弟顺序。

2026-10-14 大谱修复验证：已用 JDK 17 和 zstd-jni 1.5.7-6 JVM JAR，实际编译运行
`QyManualCodecChecks`、`QyLargeManualChecks`，均在 `-Xmx128m` 下通过。
基础回归还覆盖 100,000 节点宽树的完整读写、100,001 节点拒绝及提示内容，
以及原有坏文件、非法着法、深度上限用例。
未构建 APK，未使用清弈 GUI 验证。Android 上仍需验证：

1. 从文件管理器、分享和应用内选择器打开 QY。
2. 修改主线/分支着法和注释，切换分支，保存 QY，再由两款应用打开比较。
3. 退出并恢复分析棋谱后另存，核对原始元信息、注释和主线顺序。
4. 使用不同文档提供器保存；确认失败提示，以及短文件覆盖无残留尾部。

资源限制：输入文件和 QY 解压内容各 16 MiB，Zstandard 窗口上限 16 MiB，
100,000 节点、2,048 手路径深度、64 层嵌套分支。超限拒绝，不截断或静默删枝。
HTML 注释按文本保留和编辑，不执行 HTML。
