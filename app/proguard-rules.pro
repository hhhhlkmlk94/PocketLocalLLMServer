# Keep JNI classes and native bridge entrypoints intact.
-keepclasseswithmembers class com.localapi.llmserver.engine.NativeEngineBridge {
    native <methods>;
}
-keepclassmembers class com.localapi.llmserver.engine.NativeEngineBridge {
    *;
}
