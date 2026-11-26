#!/bin/bash
# ds-system 启动脚本:先切到项目根目录(保证 AppSettings 能找到 .env,
# 沙箱 bash 的 cd 不可用,故用脚本内的 cd),再以 jar 方式启动。
cd /d/workspace/ds-sysytem || exit 1
exec /d/jdk17/bin/java -jar target/ds-system-0.1.0.jar --server.port=8080
