#!/usr/bin/env sh
# Sourced by scripts/test-ui.sh (and unit-tested by SelectJavaScriptTest).
# SikuliX 2.0.5 only ships Intel OpenCV libraries, so on Apple Silicon the GUI, Maven and the test JVM must run on an
# x86_64 JDK 17 (Rosetta). Sets and exports JAVA_HOME to it; elsewhere it leaves JAVA_HOME untouched.
# Test overrides: TA_UNAME_S, TA_UNAME_M, TA_JAVA_HOME_CMD (replaces /usr/libexec/java_home).
ta_select_java() {
  _os="${TA_UNAME_S:-$(uname -s)}"
  _arch="${TA_UNAME_M:-$(uname -m)}"
  if [ "$_os" != "Darwin" ] || [ "$_arch" != "arm64" ]; then
    return 0
  fi
  _jh="${TA_JAVA_HOME_CMD:-/usr/libexec/java_home}"
  _x86_jdk="$("$_jh" -v 17 -a x86_64 2>/dev/null)"
  if [ -n "$_x86_jdk" ]; then
    JAVA_HOME="$_x86_jdk"; export JAVA_HOME
    echo "Apple Silicon: using x86_64 JDK 17 for SikuliX ($JAVA_HOME)"
  else
    echo "WARNING: no x86_64 JDK 17 found; Forms (SikuliX) runs will fail. Install a Temurin 17 x64 JDK." >&2
  fi
}
