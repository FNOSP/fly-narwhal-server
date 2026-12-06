#!/usr/bin/env bash
# 把 fly-narwhal-server 的 native 构建产物打进「飞鲸影视（开发版）」的 .fpk 安装包。
# 应用名 FlyNarwhalDev，与正式版 App.Native.flyNarwhalServer 可同时安装、互不干扰。
#
# 用法：
#   fnosAppCenter/build-fpk-dev.sh [--arch amd64|arm64] [--platform x86|arm]
#                                  [--bin-dir DIR] [--out-dir DIR]
#                                  [--key FILE] [--cert FILE] [--nosign]
#                                  [--fnpack FILE] [--skip-check]
#
# 开发版默认生成不签名包（等价 --nosign），便于本地反复安装调试；提供 --key/--cert
# 时按正式流程签名。
#
# 与 build-fpk.sh（正式版）的区别：**不打包外置 authx 验证器**。开发版构建没有设
# FLY_NARWHAL_BUILD_AUTHX_VERIFIER，镜像里 BUILD_AUTHX_VERIFIER=false，鉴权走内置
# 验证路径，cmd/main 也不传 -Dfly-narwhal.external-authx.bin，所以这里既不要求也不
# 拷贝 flynarwhal-authx。正式版仍然由 build-fpk.sh 打，那边的校验保持严格不变。
#
# 服务端二进制必须是用 FN_PROFILE=dev 构建的 native 镜像（application-dev.yml 在
# 构建期解析，数据目录会固定到 /var/apps/FlyNarwhalDev/shares/data）。
#
# 产物：<out-dir>/<appname>.<arch>.<version>.fpk（版本号取自 manifest）
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
PKG_DIR="${SCRIPT_DIR}/App.FlyNarwhalDev"
TOOLS_DIR="${SCRIPT_DIR}/.tools"

FNPACK_VERSION="1.3.3"
FNPACK_BASE_URL="https://static2.fnnas.com/fnpack"

case "$(uname -s)" in
  Darwin) OS=darwin ;;
  Linux) OS=linux ;;
  *) echo "unsupported host OS: $(uname -s)" >&2; exit 1 ;;
esac
case "$(uname -m)" in
  arm64|aarch64) HOST_ARCH=arm64 ;;
  x86_64|amd64) HOST_ARCH=amd64 ;;
  *) echo "unsupported host arch: $(uname -m)" >&2; exit 1 ;;
esac
# 官方下载文件名与 HOST_ARCH 不完全一致：Linux arm64 的 fnpack 叫 ...-linux-arm。
case "${OS}-${HOST_ARCH}" in
  linux-arm64) FNPACK_ARCH=arm ;;
  *) FNPACK_ARCH="${HOST_ARCH}" ;;
esac

ARCH="${HOST_ARCH}"
PLATFORM=""
BIN_DIR="${REPO_ROOT}/fly-narwhal-web/build/native/nativeCompile"
OUT_DIR="${REPO_ROOT}/dist/fpk"
FNPACK_BIN=""
SIGN_KEY=""
SIGN_CERT=""
NOSIGN=false
SKIP_CHECK=false

while [ $# -gt 0 ]; do
  case "$1" in
    --arch) ARCH="$2"; shift 2 ;;
    --platform) PLATFORM="$2"; shift 2 ;;
    --bin-dir) BIN_DIR="$2"; shift 2 ;;
    --out-dir) OUT_DIR="$2"; shift 2 ;;
    --key) SIGN_KEY="$2"; shift 2 ;;
    --cert) SIGN_CERT="$2"; shift 2 ;;
    --nosign) NOSIGN=true; shift ;;
    --fnpack) FNPACK_BIN="$2"; shift 2 ;;
    --skip-check) SKIP_CHECK=true; shift ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "unknown argument: $1" >&2; exit 1 ;;
  esac
done

if [ "${NOSIGN}" = true ] && { [ -n "${SIGN_KEY}" ] || [ -n "${SIGN_CERT}" ]; }; then
  echo "--nosign cannot be combined with --key/--cert" >&2; exit 1
fi
if [ -z "${SIGN_KEY}" ] && [ -z "${SIGN_CERT}" ]; then
  # 开发包不提交上架，默认不签名。
  NOSIGN=true
elif [ -n "${SIGN_KEY}" ] && [ -n "${SIGN_CERT}" ]; then
  [ -r "${SIGN_KEY}" ] || { echo "developer key not readable: ${SIGN_KEY}" >&2; exit 1; }
  [ -r "${SIGN_CERT}" ] || { echo "developer certificate not readable: ${SIGN_CERT}" >&2; exit 1; }
  SIGN_KEY="$(cd "$(dirname "${SIGN_KEY}")" && pwd)/$(basename "${SIGN_KEY}")"
  SIGN_CERT="$(cd "$(dirname "${SIGN_CERT}")" && pwd)/$(basename "${SIGN_CERT}")"
else
  echo "--key and --cert must be provided together" >&2; exit 1
fi

case "${ARCH}" in
  amd64) [ -n "${PLATFORM}" ] || PLATFORM=x86 ;;
  arm64) [ -n "${PLATFORM}" ] || PLATFORM=arm ;;
  *) echo "--arch must be amd64 or arm64" >&2; exit 1 ;;
esac
case "${PLATFORM}" in
  x86) case "${ARCH}" in amd64) ;; *) echo "--platform x86 requires --arch amd64" >&2; exit 1 ;; esac ;;
  arm) case "${ARCH}" in arm64) ;; *) echo "--platform arm requires --arch arm64" >&2; exit 1 ;; esac ;;
  *) echo "--platform must be x86 or arm" >&2; exit 1 ;;
esac

[ -f "${PKG_DIR}/manifest" ] || { echo "manifest not found in ${PKG_DIR}" >&2; exit 1; }
APPNAME="$(sed -n 's/^appname[[:space:]]*=[[:space:]]*//p' "${PKG_DIR}/manifest" | head -n 1 | tr -d '[:space:]')"
[ "${APPNAME}" = "FlyNarwhalDev" ] || { echo "unexpected appname in dev package: '${APPNAME}'" >&2; exit 1; }

VERSION="$(sed -n 's/^version[[:space:]]*=[[:space:]]*//p' "${PKG_DIR}/manifest" | head -n 1 | tr -d '[:space:]')"
[ -n "${VERSION}" ] || { echo "cannot read version from manifest" >&2; exit 1; }

BIN="${BIN_DIR}/fly-narwhal-server"

if [ "${SKIP_CHECK}" = false ]; then
  [ -x "${BIN}" ] || { echo "native binary missing or not executable: ${BIN} (run ./gradlew :fly-narwhal-web:linkNativeBinary first)" >&2; exit 1; }
  if [ "${OS}" = linux ]; then
    shopt -s nullglob
    sos=("${BIN_DIR}"/lib*.so)
    shopt -u nullglob
    [ ${#sos[@]} -gt 0 ] || { echo "no lib*.so next to ${BIN}; the native binary cannot run without them" >&2; exit 1; }
  fi
fi

resolve_fnpack() {
  if [ -n "${FNPACK_BIN}" ]; then
    echo "${FNPACK_BIN}"
    return
  fi
  # 各平台二进制随仓库一起提供，构建机不需要联网下载。
  local vendored="${SCRIPT_DIR}/fnpack-${FNPACK_VERSION}-${OS}-${FNPACK_ARCH}"
  if [ -x "${vendored}" ]; then
    echo "${vendored}"
    return
  fi
  local cached="${TOOLS_DIR}/fnpack-${FNPACK_VERSION}-${OS}-${FNPACK_ARCH}"
  if [ ! -x "${cached}" ]; then
    local url="${FNPACK_BASE_URL}/fnpack-${FNPACK_VERSION}-${OS}-${FNPACK_ARCH}"
    mkdir -p "${TOOLS_DIR}"
    echo "downloading fnpack ${FNPACK_VERSION}: ${url}" >&2
    curl -fsSL -o "${cached}" "${url}"
    chmod +x "${cached}"
  fi
  echo "${cached}"
}
FNPACK="$(resolve_fnpack)"

# 1. 同步构建产物到 app/server/（该目录不入库）。
# 注意：在临时副本里操作，打包失败也不会在仓库里留下半截产物。
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "${WORK_DIR}"' EXIT
cp -a "${PKG_DIR}/." "${WORK_DIR}/"

SERVER_DIR="${WORK_DIR}/app/server"
rm -rf "${SERVER_DIR}"
mkdir -p "${SERVER_DIR}"
if [ "${SKIP_CHECK}" = false ]; then
  cp -p "${BIN}" "${SERVER_DIR}/fly-narwhal-server"
  if compgen -G "${BIN_DIR}/fly-narwhal-server-*" >/dev/null; then
    cp -p "${BIN_DIR}"/fly-narwhal-server-* "${SERVER_DIR}/"
  fi
  if [ "${OS}" = linux ]; then
    cp -p "${BIN_DIR}"/lib*.so "${SERVER_DIR}/"
  fi
  chmod +x "${SERVER_DIR}/fly-narwhal-server"
else
  echo "WARN: --skip-check, packing without server binaries (package will not start)" >&2
fi

# 2. platform 只对本次打包生效，不改动仓库里的 manifest
sed -i.bak "s/^platform[[:space:]]*=.*/platform              = ${PLATFORM}/" "${WORK_DIR}/manifest"
rm -f "${WORK_DIR}/manifest.bak"

# 生命周期脚本和 CGI 必须可执行：fnOS 直接 fork/exec 它们，缺执行位会以
# "fork/exec .../cmd/install_init: permission denied" 回滚安装。
# 打包前统一补上，避免检出时丢了文件模式就打出装不上的包。
chmod +x "${WORK_DIR}"/cmd/* "${WORK_DIR}/app/ui/index.cgi"
for f in "${WORK_DIR}"/cmd/*; do
  [ -x "$f" ] || { echo "lifecycle script not executable: $f" >&2; exit 1; }
done

# 3. fnpack build
echo "fnpack: ${FNPACK}"
FNPACK_ARGS=()
if [ "${NOSIGN}" = true ]; then
  echo "WARN: building an unsigned package for local debugging only" >&2
  FNPACK_ARGS+=(--nosign)
else
  FNPACK_ARGS+=(--key "${SIGN_KEY}" --cert "${SIGN_CERT}")
fi
( cd "${WORK_DIR}" && "${FNPACK}" build "${FNPACK_ARGS[@]}" )

FPK_IN="${WORK_DIR}/${APPNAME}.fpk"
[ -f "${FPK_IN}" ] || FPK_IN="$(find "${WORK_DIR}" -maxdepth 1 -name '*.fpk' | head -n 1)"
[ -f "${FPK_IN}" ] || { echo "fnpack did not produce an .fpk in ${WORK_DIR}" >&2; ls -la "${WORK_DIR}" >&2; exit 1; }

# 签名包应带上 META-INF；缺失说明 fnpack 静默跳过了签名。
if [ "${NOSIGN}" = false ]; then
  tar -tzf "${FPK_IN}" | grep -q 'META-INF/developer.crt' || {
    echo "signed package is missing META-INF/developer.crt: ${FPK_IN}" >&2
    exit 1
  }
fi

# 4. 落盘：FlyNarwhalDev.<arch>.<version dots->underscores>.fpk
mkdir -p "${OUT_DIR}"
OUT_FPK="${OUT_DIR}/${APPNAME}.${ARCH}.$(echo "${VERSION}" | tr '.' '_').fpk"
mv "${FPK_IN}" "${OUT_FPK}"

echo "built: ${OUT_FPK}"
ls -lh "${OUT_FPK}"
if command -v sha256sum >/dev/null 2>&1; then
  sha256sum "${OUT_FPK}"
else
  shasum -a 256 "${OUT_FPK}"
fi
