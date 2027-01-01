package com.yuwen.app

import android.app.Application
import java.io.File

class YuwenApp : Application() {
    override fun onCreate() {
        super.onCreate()
        preloadBundledOnnxRuntime(applicationInfo.nativeLibraryDir)
        com.yuwen.app.data.SettingsRepo.init(this)
        com.yuwen.app.voice.PcVoiceBridge.init(this)
    }

    companion object {
        @Volatile private var preloaded = false

        /** 避免系统分区同名裁剪版 libonnxruntime.so（无 OrtGetApiBase 符号）抢占链接，强制按绝对路径预加载 App 自带 ORT */
        @Synchronized
        fun preloadBundledOnnxRuntime(nativeLibDir: String) {
            if (preloaded) return
            preloaded = true
            for (name in listOf("libonnxruntime.so", "libonnxruntime4j_jni.so", "libsherpa-onnx-c-api.so", "libsherpa-onnx-cxx-api.so", "libsherpa-onnx-jni.so")) {
                try {
                    val f = File(nativeLibDir, name)
                    if (f.exists()) System.load(f.absolutePath) else System.loadLibrary(name.removePrefix("lib").removeSuffix(".so"))
                    android.util.Log.i("YuwenApp", "Loaded OK: $name from ${f.absolutePath}")
                } catch (t: Throwable) {
                    android.util.Log.e("YuwenApp", "Load FAILED: $name -> ${t.message}", t)
                }
            }
        }
    }
}
