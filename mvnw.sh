#!/bin/bash
# Maven 启动包装:本环境 mvn shell 脚本依赖缺失(dirname/expr),直接用 classworlds 启动器
export JAVA_HOME="/d/jdk17"
MVN_HOME="D:\\apache-maven-3.9.11-bin\\apache-maven-3.9.11"
exec "$JAVA_HOME/bin/java" \
  -classpath "$MVN_HOME\\boot\\plexus-classworlds-2.9.0.jar" \
  "-Dclassworlds.conf=$MVN_HOME\\bin\\m2.conf" \
  "-Dmaven.home=$MVN_HOME" \
  "-Dmaven.multiModuleProjectDirectory=D:\\workspace\\ds-sysytem" \
  org.codehaus.plexus.classworlds.launcher.Launcher "$@"
