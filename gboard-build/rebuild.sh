#!/bin/sh
set -eu
cd "$(dirname "$0")"
exec ./jdk-21.0.12.1+1-jre/Contents/Home/bin/java -Xmx4g -jar morphe.jar patch \
  -p patches-3.10.0.mpp --bytecode-mode FULL \
  -o GboardWu-18.0.3-patches-3.10.0.apk -r patch-result.json gboard-original.apk
