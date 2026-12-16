package app.convrec.mobile.transcribe

/** JNI bridge to whisper.cpp (src/main/cpp/whisper_jni.cpp). */
object WhisperNative {
    val available: Boolean = try {
        System.loadLibrary("convrec_whisper"); true
    } catch (_: UnsatisfiedLinkError) { false }

    external fun init(modelPath: String): Long
    external fun free(ctx: Long)

    /** UTF-8, one line per segment: "t0\tt1\ttext" with t0/t1 in centiseconds. */
    private external fun transcribeRaw(ctx: Long, pcm16k: FloatArray, threads: Int): ByteArray

    fun transcribe(ctx: Long, pcm16k: FloatArray, threads: Int): String =
        String(transcribeRaw(ctx, pcm16k, threads), Charsets.UTF_8)
}
