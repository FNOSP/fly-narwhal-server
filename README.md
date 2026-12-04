# fly-narwhal-server

飞鲸影视客户端的服务端

## 项目简介
作为飞鲸影视客户端的后端服务，配合飞鲸影视客户端实现弹幕拉取和缓存、电视节目智能片头/片尾检测等功能。

## 部署教程

> 服务端已上架应用中心，请优先从飞牛应用中心下载使用

### 准备工作
无需安装 Java：服务端以 GraalVM 原生二进制形式发布，自带运行时。

### 使用 releases 中打包好的二进制（推荐）

服务端不再发布 jar，只发布 Linux 原生二进制，按 CPU 架构分为两个包：

| 架构 | 文件名 |
| --- | --- |
| x86_64 / amd64 | `fly-narwhal-server-linux-amd64-{version}.tar.gz` |
| ARM64 / aarch64 | `fly-narwhal-server-linux-arm64-{version}.tar.gz` |

在 [releases](https://github.com/FNOSP/fly-narwhal-server/releases/latest) 页面下载与你的
NAS 架构匹配的包，放到飞牛 NAS 某个目录下并解压：

```bash
tar -xzf fly-narwhal-server-linux-amd64-{version}.tar.gz
```

> 解压后是同目录下的一个可执行文件加若干 `lib*.so`，**必须放在一起**，程序启动时会从同目录加载它们。
> 压缩包已保留可执行权限，无需再 `chmod +x`。

### 运行
1. **在终端工具中进入解压目录**

2. **后台运行**：

   ```bash
   # 服务默认运行在 5365 端口
   nohup ./fly-narwhal-server > /dev/null 2>&1 &

   # 如果需要更换默认端口
   nohup ./fly-narwhal-server --server.port=8080 > /dev/null 2>&1 &
   ```

   > **建议加上内存参数**，否则进程占用会明显偏高。原生镜像使用的 Serial GC
   > 默认允许堆增长到物理内存的 80%，并且回收后不把空闲页还给系统，实测评测中
   > 常驻内存会因此停在 200MB 上下；加上下面三个参数后可以降到 120MB 左右：
   >
   > ```bash
   > nohup ./fly-narwhal-server \
   >   -XX:MaxHeapSize=67108864 \
   >   -XX:MaxHeapFree=8388608 \
   >   -XX:StackSize=524288 \
   >   > /dev/null 2>&1 &
   > ```
   >
   > 含义依次是：堆上限 64MB、回收后只保留 8MB 空闲堆（这样 GC 会主动把多余
   > 的页交还系统）、每线程栈减半到 512KB。如果日志里出现 `OutOfMemoryError`
   > （剧集特别多、并发分析时可能出现），把 `MaxHeapSize` 提高即可，
   > 例如 `134217728` 是 128MB，另外两个不用动。

3. **停止服务**：

   ```bash
   kill $(lsof -t -i:5365)
   ```

#### 用脚本管理（可选）

仓库根目录提供了 [`run.sh.example`](run.sh.example)，包含上面的内存参数以及
`start` / `stop` / `restart` / `status` 四个命令，省去每次手写启动参数：

```bash
cp run.sh.example run.sh && chmod +x run.sh
./run.sh start      # 默认 5365 端口，可用 SERVER_PORT=8080 ./run.sh start 覆盖
./run.sh status
./run.sh stop
```

内存参数可用环境变量覆盖，例如 `FLY_NARWHAL_MAX_HEAP=134217728 ./run.sh start`。

### 从源码构建

#### 准备工作
- 安装 GraalVM JDK 21（需要其中的 `native-image`）
- 原生镜像**只能为本机架构构建**，无法交叉编译：在 x86_64 机器上编出 amd64，
  在 ARM64 机器上编出 arm64

#### 构建二进制
1. **克隆项目：**
   ```bash
   git clone https://github.com/FNOSP/fly-narwhal-server
   cd fly-narwhal-server
   ```
2. **赋予脚本执行权限**：
   ```bash
   chmod +x gradlew
   ```
3. **清理并构建**：
   ```bash
   ./gradlew clean :fly-narwhal-web:linkNativeBinary -x test
   ```
4. **产物位置**：`fly-narwhal-web/build/native/nativeCompile/`
   下的 `fly-narwhal-server`（以及同目录的 `lib*.so`，需一并分发）

### Docker 部署

镜像内置的是原生二进制（没有 JRE），所以 `docker build` 之前必须先在本机构建好：

```bash
./gradlew clean :fly-narwhal-web:linkNativeBinary -x test
```

> 原生镜像只能为本机架构构建，因此镜像也要在与目标运行环境相同的架构上构建。

#### 使用 Docker Compose 启动
1. **确保已安装 Docker 和 Docker Compose**。
2. **在项目根目录下运行：**
   ```bash
   docker-compose up -d --build
   ```
如果使用 nvidia 显卡编解码：
1. **在宿主机安装 NVIDIA Container Toolkit**

   **参考:**

   安装 NVIDIA Container Toolkit](https://docs.nvidia.com/datacenter/cloud-native/container-toolkit/latest/install-guide.html)

   Linux 使用 CUDA Docker 镜像加速视频转码](https://www.cnblogs.com/myzony/p/18270956/linux-cuda-docker-video-transcoding)

2. **修改 docker-compose.nvidia.yml 文件中的挂载路径，添加媒体库路径映射**

3. **构建镜像**

```shell
docker compose -f docker-compose.nvidia.yml build
```
##### 运行

```shell
docker compose -f docker-compose.nvidia.yml up -d
```

## 使用 SDK 调用服务端

官方提供两套 SDK，可直接作为 git 依赖引用：

- [fly-narwhal-sdk-flutter](https://github.com/Jankin-Wu/fly-narwhal-sdk-flutter) — Flutter / Dart 客户端。
- [fly-narwhal-sdk-nodejs](https://github.com/Jankin-Wu/fly-narwhal-sdk-nodejs) — Node.js / TypeScript 客户端。

两套 SDK 只包含**飞鲸服务端自身**的 `/api/**` 接口（版本、授权码、智能分析、弹幕、缩略图等），
不包含飞牛影视（fnOS）媒体接口，也不包含其 Authx / Signx 签名。需要媒体库、条目、播放等
飞牛影视接口时，请直接调用 NAS 上的飞牛媒体 API。

### 地址与授权码

初始化时需要提供两个运行时参数：

- `serverBaseUrl`：飞鲸服务端地址，按实际部署填写，例如 `http://<host>:5365`。
- `authCode`：运行时提供的 FNK2 授权码。

### Flutter

在 `pubspec.yaml` 中引用：

```yaml
dependencies:
  flynarwhal_sdk:
    git:
      url: https://github.com/Jankin-Wu/fly-narwhal-sdk-flutter.git
      ref: master
```

最小调用：

```dart
import 'package:flynarwhal_sdk/flynarwhal_sdk.dart';

final client = await FlyNarwhalClient.create(
  SdkConfig(
    serverBaseUrl: 'http://<host>:5365',
    authCode: 'FNK2_...',
  ),
);

print(await client.server.getVersion());
client.close();
```

### Node.js

在 `package.json` 中引用（要求 Node.js 18 及以上）：

```json
{
  "dependencies": {
    "@flynarwhal/sdk": "git+https://github.com/Jankin-Wu/fly-narwhal-sdk-nodejs.git"
  }
}
```

最小调用：

```js
const { FlyNarwhalClient } = require('@flynarwhal/sdk');

async function main() {
  const client = await FlyNarwhalClient.create({
    serverBaseUrl: 'http://<host>:5365',
    authCode: 'FNK2_...',
  });

  console.log(await client.server.getVersion());
  client.close();
}

main();
```

### 常用能力

| 能力 | Flutter / Node.js |
|---|---|
| 版本 | `client.server.getVersion()` |
| 激活 / 授权信息 | `client.server.activate(...)`、`client.server.me()` |
| 智能分析 | `client.analysis.status(...)`、`client.analysis.segments(...)` |
| 智能跳过配置 | `client.analysis.getSmartSkipConfig(...)`、`client.analysis.saveSmartSkipConfig(...)` |
| 硬件加速 | `client.analysis.hardwareAcceleration()` |
| 弹幕 | `client.danmu.getDanmaku(...)` |
| 缩略图 | `client.server.request('/api/analysis/thumbnails/status', ...)`、`client.server.requestBytes('/api/analysis/thumbnails/sprite', ...)` |
| 通用 `/api` 请求 | `client.server.request(...)`、`client.server.requestBytes(...)` |

### 编译模式

两套 SDK 默认都是 **release** 编译，dev 需要显式指定：

- Flutter：默认 release；dev 使用 `flutter run -d macos --dart-define=FLY_SDK_MODE=dev`。
- Node.js：`npm install` 默认按 release 构建；dev 使用 `FLY_SDK_MODE=dev npm install` 或 `npm run build:dev`。

release 需要白盒程序，dev 不需要。release 目前支持 macOS / Windows / Linux 桌面端；其他平台请使用 dev 模式。

## 🙏 特别感谢
本项目参考或使用了以下开源项目：
- [intro-skipper](https://github.com/intro-skipper/intro-skipper) - 自动检测并跳过片头/片尾字幕的 Jellyfin 插件。
- [fnos-tv](https://github.com/thshu/fnos-tv) - 基于飞牛影视接口开发的网页端
