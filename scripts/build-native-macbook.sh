#!/usr/bin/env bash
# MacBook 专用 native-image 构建入口（本机 64G 内存）。
#
# 与 scripts/build-native.sh 完全一致，唯一区别：把 native-image 宿主 JVM 的
# 堆上限从默认的 16g 放宽到 24g，减少 AOT / 指针分析阶段的 GC 抖动和耗时。
#   - 其它机器（16G/32G 内存）直接用 scripts/build-native.sh，默认 16g 即可；
#   - 需要临时覆盖：NATIVE_IMAGE_XMX=20g ./scripts/build-native-macbook.sh
# 其余环境变量（MODULES / SKIP_INSTALL / CHECK_ONLY / FORCE_UPDATE / GRAALVM_HOME ...）
# 全部原样沿用 build-native.sh 的语义。
set -euo pipefail

export NATIVE_IMAGE_XMX="${NATIVE_IMAGE_XMX:-24g}"
exec "$(cd "$(dirname "$0")" && pwd)/build-native.sh" "$@"