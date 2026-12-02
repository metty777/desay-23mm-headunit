# R8 混淆规则（build.sh 设置了 R8_JAR 时启用）
#
# 清单里声明的 Activity / Service / Receiver / Application 由 aapt2 生成的规则保留（build/aapt2.pro）。
# 程序里没有用到反射；图标等资源是按名字取的（getIdentifier），与类名无关；所以其余类都可以自由改名、裁剪。

# 崩溃堆栈里保留行号（配合 build/mapping.txt 可以还原成源码位置；mapping 文件不随安装包发布）
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

-dontwarn **
-dontnote **
