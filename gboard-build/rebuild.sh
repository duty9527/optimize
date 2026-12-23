#!/bin/sh
set -eu
cd "$(dirname "$0")"
exec ./jdk-21.0.12.1+1-jre/Contents/Home/bin/java -Xmx4g -jar morphe.jar patch \
  --keystore=morphe-data/morphe.keystore \
  -p patches-5.1.1.mpp \
  -o GboardWu-18.8.3-patches-5.1.1.apk -r patch-result.json gboard-original.apk
