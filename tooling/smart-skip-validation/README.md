# Smart skip 离线验证工具

此 runner 直接调用当前 core 的 `AnalyzerFactory`、`FFmpegWrapper` 和分析器，不启动 Web、不访问数据库；只读取媒体，不写入媒体文件。它依赖包含 `CreditsPreviewDeriver`、`MediaFileVersion`、多片尾 API 和 `verifyCapabilities` 的新 core，不兼容旧 core。需要对比 baseline 时，请在对应代码版本分别准备 runner 与依赖，保存各自输出后比较；不要混用不同版本的 class 与 jar。

## 构建与打包

在服务端仓库根目录执行（要求项目所需 JDK、Gradle 及依赖已就绪）：

```sh
./gradlew -I tooling/smart-skip-validation/copy-runtime.gradle :fly-narwhal-core:copyValidationRuntime
javac -encoding UTF-8 -cp 'tooling/smart-skip-validation/lib/*' -d tooling/smart-skip-validation tooling/smart-skip-validation/NasMediaValidation.java
```

将 `tooling/smart-skip-validation/` 连同生成的 `NasMediaValidation.class` 和 `lib/` 复制到目标机器。目标机器需兼容项目的 Java 版本，并在 PATH 提供 core 需要的 ffmpeg；分析引擎可能需要 ffmpeg 的 chromaprint 支持。目标机器上：

```sh
java -cp 'tooling/smart-skip-validation:tooling/smart-skip-validation/lib/*' NasMediaValidation /path/to/manifest.json /path/to/result.json
```

上述 classpath 分隔符用于 Linux/macOS；Windows 用 `;`。输入、输出和媒体路径必须互不指向同一文件；输出文件若已存在会被覆盖。相对媒体路径按进程当前工作目录解析。不要将输出放在媒体目录中。

## Manifest

```json
{
  "seasons": [
    {
      "id": "season-1",
      "derivePreviewFromCredits": false,
      "episodes": [
        { "number": 1, "path": "/media/episode-01.mkv" },
        { "number": 2, "path": "/media/episode-02.mkv" }
      ]
    }
  ]
}
```

逐季、逐模式串行；同季集数作为一个 batch 送入每个 analyzer，以保留跨集指纹匹配语义。使用 `SmartSkipConfig.defaultConfig()` 和 `AnalyzerAction.DEFAULT`，按 core 当前默认值启用模式；默认不启用商业广告扫描。所有模式完成后逐集调用 `CreditsPreviewDeriver.derive`，只有显式设置 `derivePreviewFromCredits` 且满足 core 条件才会派生预告。所有输入按电视剧处理，anime 使用 core 默认配置。

每集包含文件版本、时长、章节、各模式的启用/已分析状态、动作与片段、完整 `creditsSegments`/`commercialSegments`、状态和错误。片段时间单位为秒。`metadataElapsedMs` 仅计该集元数据探测；分析器跨集批处理，无法准确分摊到单集，`modeElapsedMs` 和 `elapsedMs` 分别记录整季各模式及整季耗时。失败集的结果可能不完整；分析器内部捕获的异常可能只在日志中提供细节，JSON 会标记通用错误。文件在分析中发生变化也标记失败。

全部完成退出码 0，任一集失败时仍写结果并退出 1；参数错误退出 2，其他启动或写入错误为非零退出。能力检查与 manifest 校验失败会直接中止，不保证产生结果文件。

CLI 本身不并发处理季或模式。core 当前未提供统一 ffmpeg 线程数上限，因此不能保证单个 ffmpeg 进程只用一个线程；需要额外限制 CPU 时应使用目标系统提供的资源控制工具。分析过程会消耗 CPU 和磁盘带宽，请自行控制任务数量。
