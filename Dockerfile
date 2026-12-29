FROM linuxserver/ffmpeg:version-8.0-cli

# No JRE: the server ships as a GraalVM native image. GraalVM only produces
# binaries for the machine that builds them, so build this image on the same
# architecture you intend to run it on.
WORKDIR /app

# 复制本地构建好的原生二进制（含它依赖的同级 lib*.so）
# 请确保在执行 docker build 之前已经运行了
#   ./gradlew :fly-narwhal-web:linkNativeBinary -x test
# 二进制在启动时会 dlopen 同目录下的 lib*.so，两者必须一起拷进来。
# linkNativeBinary 会额外产出一个不带版本号的 fly-narwhal-server，方便这里引用固定路径。
COPY fly-narwhal-web/build/native/nativeCompile/ /app/

# authx 验签器以独立文件形式随二进制同目录分发，运行时由 fly-narwhal-server
# 从自身所在目录解析（见 ExternalAuthxVerifier.resolveExternalBinary）。
# 它不在 nativeCompile/ 里，必须单独拷入，否则启动后无法验签。
# 构建时需带 FLY_NARWHAL_BUILD_AUTHX_VERIFIER=1，产物架构须与镜像一致。
COPY fly-narwhal-web/build/generated-resources/authx-verifier/native/authx/linux-amd64/flynarwhal-authx /app/flynarwhal-authx

# 白盒验签器同样以独立文件分发，运行时从二进制同目录解析
# （见 ExternalWbVerifier.resolveExternalBinary），无需 -D 指定。
# 构建时需带 FLY_NARWHAL_BUILD_WB_VERIFIER=1，产物架构须与镜像一致；
# 缺失时 release 服务端会以 4108 拒绝所有 FNK2 请求（fail-closed）。
COPY fly-narwhal-web/build/generated-resources/whitebox/native/wb/linux-amd64/flynarwhal-wb /app/flynarwhal-wb

# 暴露端口
EXPOSE 5365

# 设置时区为 Asia/Shanghai
ENV TZ=Asia/Shanghai

# 设置数据卷
VOLUME /app/data

# 启动命令
# 内存参数（native image Serial GC，已在 0.9.0 二进制上验证）：
#   MaxHeapSize=64MB 堆上限（默认是物理内存的 80%，RSS 会一路涨上去）
#   MaxHeapFree=8MB  限制 GC 后保留的空闲堆，让 Serial GC 把多余页还给 OS
#   StackSize=512KB  每线程栈减半（默认 1MB）
# 默认仅监听 IPv4（0.0.0.0），不监听 IPv6 通配地址 [::]：preferIPv4Stack 才能让
# Java 的 0.0.0.0 真正只绑定 IPv4。如确需 IPv6 双栈监听，请覆盖 entrypoint 去掉
# -Djava.net.preferIPv4Stack=true 并传 --server.address=:: 。
ENTRYPOINT ["/app/fly-narwhal-server", "-XX:MaxHeapSize=67108864", "-XX:MaxHeapFree=8388608", "-XX:StackSize=524288", "-Djava.net.preferIPv4Stack=true", "--server.address=0.0.0.0"]
