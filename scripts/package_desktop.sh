#!/usr/bin/env bash
# Build and package the desktop EKA2L1 release locally.
#
# Mirrors .github/workflows/build.yml for the macOS and Windows jobs, while
# intentionally skipping the CI test target. Run from any directory:
#   ./scripts/package_desktop.sh macos
#   ./scripts/package_desktop.sh windows
#
# Requirements:
# - macOS: Xcode command line tools, CMake, Qt 6.9.3 (Qt's bin on PATH or
#   QT_ROOT_DIR set), and Homebrew ccache (optional but recommended).
# - Windows: Git Bash launched from a VS 2022 x64 Developer Command Prompt,
#   CMake, Qt 6.9.3 MSVC 2022 x64 (QT_ROOT_DIR set), and optional
#   IQTA_TOOLS for Qt's OpenSSL 3 DLLs.

set -euo pipefail

readonly script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly project_root="$(cd "${script_dir}/.." && pwd)"
readonly target="${1:-}"
readonly configuration="${EKA2L1_CONFIGURATION:-Release}"
readonly output_root="${EKA2L1_OUTPUT_DIR:-${project_root}/dist}"

die() {
  echo "error: $*" >&2
  exit 1
}

require_command() {
  command -v "$1" >/dev/null 2>&1 || die "required command not found: $1"
}

qt_prefix() {
  if [[ -n "${QT_ROOT_DIR:-}" ]]; then
    printf '%s\n' "${QT_ROOT_DIR}"
    return
  fi
  if [[ -n "${QT_DIR:-}" ]]; then
    printf '%s\n' "${QT_DIR}"
    return
  fi

  local candidate
  for candidate in /opt/homebrew/opt/qt /opt/homebrew/opt/qt@6 /opt/homebrew/opt/qtbase /usr/local/opt/qt /usr/local/opt/qt@6 /usr/local/opt/qtbase; do
    if [[ -x "${candidate}/bin/qmake" ]]; then
      printf '%s\n' "${candidate}"
      return
    fi
  done

  if command -v brew >/dev/null 2>&1; then
    for candidate in "$(brew --prefix qt 2>/dev/null || true)" "$(brew --prefix qt@6 2>/dev/null || true)" "$(brew --prefix qtbase 2>/dev/null || true)"; do
      if [[ -n "${candidate}" && -x "${candidate}/bin/qmake" ]]; then
        printf '%s\n' "${candidate}"
        return
      fi
    done
  fi

  local qmake
  for qmake in qmake6 qmake; do
    if command -v "${qmake}" >/dev/null 2>&1; then
      "${qmake}" -query QT_INSTALL_PREFIX
      return
    fi
  done
  die "Qt 6 with qmake/macdeployqt is required; set QT_ROOT_DIR, add qmake6 to PATH, or repair the Homebrew Qt installation with: brew reinstall qt"
}

qt_cmake_prefix() {
  if [[ -n "${QT_ROOT_DIR:-}" ]]; then
    printf '%s\n' "${QT_ROOT_DIR}"
    return
  fi
  if [[ -n "${QT_DIR:-}" ]]; then
    printf '%s\n' "${QT_DIR}"
    return
  fi

  if command -v brew >/dev/null 2>&1; then
    local formula candidate joined=""
    for formula in qtbase qtdeclarative qtsvg qttools; do
      candidate="$(brew --prefix "${formula}" 2>/dev/null || true)"
      if [[ -n "${candidate}" && -d "${candidate}/lib/cmake" ]]; then
        [[ -z "${joined}" ]] || joined="${joined};"
        joined="${joined}${candidate}"
      fi
    done
    if [[ -n "${joined}" ]]; then
      printf '%s\n' "${joined}"
      return
    fi
  fi

  qt_prefix
}

archive_directory() {
  local input_dir="$1"
  local archive_path="$2"
  [[ -d "${input_dir}" ]] || die "package directory does not exist: ${input_dir}"
  mkdir -p "${output_root}"
  local archive_absolute
  archive_absolute="$(cd "${output_root}" && pwd)/$(basename "${archive_path}")"
  rm -f "${archive_absolute}"
  (cd "${input_dir}" && cmake -E tar cf "${archive_absolute}" --format=zip .)
  echo "package created: ${archive_absolute}"
}

package_macos() {
  [[ "$(uname -s)" == "Darwin" ]] || die "macos packaging must run on macOS"
  require_command cmake

  local prefix
  prefix="$(qt_prefix)"
  [[ -x "${prefix}/bin/macdeployqt" ]] || die "macdeployqt not found below ${prefix}/bin"
  local cmake_prefix
  cmake_prefix="$(qt_cmake_prefix)"
  local -a component_dirs=()
  if command -v brew >/dev/null 2>&1; then
    local qttools_prefix qtsvg_prefix
    qttools_prefix="$(brew --prefix qttools 2>/dev/null || true)"
    qtsvg_prefix="$(brew --prefix qtsvg 2>/dev/null || true)"
    if [[ -d "${qttools_prefix}/lib/cmake/Qt6LinguistTools" ]]; then
      component_dirs+=(
        "-DQt6LinguistTools_DIR=${qttools_prefix}/lib/cmake/Qt6LinguistTools"
      )
    fi
    if [[ -d "${qtsvg_prefix}/lib/cmake/Qt6Svg" ]]; then
      component_dirs+=("-DQt6Svg_DIR=${qtsvg_prefix}/lib/cmake/Qt6Svg")
    fi
  fi

  if [[ "$(uname -m)" == "arm64" && ! -d "${project_root}/src/external/ffmpeg/macos/arm64" ]]; then
    (cd "${project_root}/src/external/ffmpeg" && sh macos_arm64-build.sh)
  fi

  local configuration_lower
  configuration_lower="$(printf '%s' "${configuration}" | tr '[:upper:]' '[:lower:]')"
  local build_dir="${project_root}/build/local-macos-${configuration_lower}"
  cmake -S "${project_root}" -B "${build_dir}" \
    -DCI=ON \
    -DEKA2L1_ENABLE_SCRIPTING_ABILITY=OFF \
    -DEKA2L1_DEPLOY_DMG=ON \
    -DEKA2L1_ENABLE_UNEXPECTED_EXCEPTION_HANDLER=ON \
    -DEKA2L1_ENABLE_DISCORD_RICH_PRESENCE=ON \
    -DCMAKE_PREFIX_PATH="${cmake_prefix}" \
    -DCMAKE_BUILD_TYPE="${configuration}" \
    "${component_dirs[@]}"
  cmake --build "${build_dir}" --config "${configuration}" --parallel 4 --target eka2l1_qt

  local arch
  arch="$(uname -m)"
  [[ "${arch}" == "x86_64" ]] || [[ "${arch}" == "arm64" ]] || arch="${arch}"
  local dmg_path
  dmg_path="$(find "${build_dir}" -type f -iname '*.dmg' -print -quit)"
  [[ -n "${dmg_path}" ]] || die "macdeployqt did not produce a DMG in ${build_dir}"
  mkdir -p "${output_root}"
  cp "${dmg_path}" "${output_root}/EKA2L1-MacOS-${arch}.dmg"
  echo "package created: ${output_root}/EKA2L1-MacOS-${arch}.dmg"
}

package_windows() {
  case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) ;;
    *) die "windows packaging must run in Git Bash/MSYS from a VS 2022 x64 Developer Command Prompt" ;;
  esac
  require_command cmake
  require_command powershell.exe

  local prefix
  prefix="$(qt_prefix)"
  [[ -x "${prefix}/bin/windeployqt.exe" ]] || die "windeployqt.exe not found below ${prefix}/bin"

  local configuration_lower
  configuration_lower="$(printf '%s' "${configuration}" | tr '[:upper:]' '[:lower:]')"
  local build_dir="${project_root}/build/local-windows-${configuration_lower}"
  cmake -S "${project_root}" -B "${build_dir}" \
    -G "Visual Studio 17 2022" -A x64 \
    -DCI=ON \
    -DEKA2L1_ENABLE_UNEXPECTED_EXCEPTION_HANDLER=ON \
    -DEKA2L1_NO_TERMINAL=ON \
    -DEKA2L1_ENABLE_DISCORD_RICH_PRESENCE=ON \
    -DCMAKE_PREFIX_PATH="${prefix}" \
    -DCMAKE_BUILD_TYPE="${configuration}"
  cmake --build "${build_dir}" --config "${configuration}" --parallel 4 --target eka2l1_qt updater

  if [[ -n "${IQTA_TOOLS:-}" ]]; then
    local dll source
    for dll in libcrypto-3-x64.dll libssl-3-x64.dll; do
      source="$(find "${IQTA_TOOLS}" -type f -iname "${dll}" -print -quit)"
      if [[ -n "${source}" ]]; then
        cp "${source}" "${build_dir}/bin/"
      else
        echo "warning: ${dll} not found below IQTA_TOOLS" >&2
      fi
    done
  else
    echo "warning: IQTA_TOOLS is not set; copy OpenSSL 3 DLLs beside eka2l1_qt.exe if needed" >&2
  fi

  archive_directory "${build_dir}/bin" "${output_root}/EKA2L1-Windows-x86_64.zip"
}

case "${target}" in
  macos) package_macos ;;
  windows) package_windows ;;
  *)
    echo "usage: $0 {macos|windows}" >&2
    exit 64
    ;;
esac
