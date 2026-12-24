package io.github.libxposed.api

// libxposed は compileOnly のため、JVM テストで GalleryHook を読み込むのに必要な型だけを用意する。
internal interface XposedInterface
internal abstract class XposedModule : XposedInterface
