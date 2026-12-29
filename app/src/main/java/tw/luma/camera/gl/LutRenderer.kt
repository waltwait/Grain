package tw.luma.camera.gl

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import android.view.Surface
import tw.luma.camera.camera.PhotoCrop
import tw.luma.camera.lut.CubeLut
import tw.luma.camera.raw.RawTone
import tw.luma.camera.lut.LutEncoding
import java.nio.ByteBuffer
import java.nio.ByteOrder
import tw.luma.camera.performance.grainTrace
import kotlin.math.ceil
import kotlin.math.sqrt

data class FilterSettings(
    val lut: CubeLut? = null,
    val strength: Float = 1f,
    val brightnessEv: Float = 0f,
    val encoding: LutEncoding = LutEncoding.SRGB,
    val warmth: Float = 0f,
    val tint: Float = 0f,
    /** The editor's RAW tone, −100..100 ([RawTone.toneGain]); only linear (RAW) input uses them, so [isNoOp] ignores them. */
    val highlights: Float = 0f,
    val shadows: Float = 0f,
) {
    val isNoOp get() = (lut == null || strength <= 0f) && brightnessEv == 0f && warmth == 0f && tint == 0f
}

/** All methods run on the owning GL thread. Separate contexts are used for preview and export. */
class EglCore : AutoCloseable {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val config: EGLConfig
    private val context: EGLContext
    private val parking: EGLSurface

    init {
        check(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)) { "無法初始化 GPU 顯示" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val attrs = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE)
        check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, IntArray(1), 0) && configs[0] != null) { "此裝置無法建立 OpenGL ES 3 濾鏡" }
        config = configs[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "此裝置不支援 OpenGL ES 3" }
        parking = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        makeCurrent(parking)
    }

    fun window(surface: Surface): EGLSurface = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0).also {
        check(it != EGL14.EGL_NO_SURFACE) { "無法建立相機預覽輸出" }
    }
    fun makeCurrent(surface: EGLSurface = parking) { check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "GPU context 已失效" } }
    fun swap(surface: EGLSurface) { check(EGL14.eglSwapBuffers(display, surface)) { "相機預覽 Surface 已失效" } }
    fun timestamp(surface: EGLSurface, ns: Long) { check(EGLExt.eglPresentationTimeANDROID(display, surface, ns)) { "無法設定影片時間戳" } }
    fun destroy(surface: EGLSurface) { makeCurrent(); EGL14.eglDestroySurface(display, surface) }
    override fun close() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, parking)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
    }
}

class LutRenderer(private val external: Boolean) : AutoCloseable {
    private val program: Int
    private val position: Int
    private val uv: Int
    private var appliedSettings: FilterSettings? = null
    private val defaultMin = floatArrayOf(0f, 0f, 0f)
    private val defaultMax = floatArrayOf(1f, 1f, 1f)
    private val lutTexture = texture(GLES30.GL_TEXTURE_2D)
    private var uploaded: CubeLut? = null
    private var columns = 1
    private val vertices = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)); position(0)
    }
    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val uniforms = mutableMapOf<String, Int>()

    init {
        val vertex = """
            attribute vec2 aPosition;
            attribute vec2 aUv;
            uniform mat4 uTransform;
            varying vec2 vUv;
            void main() { gl_Position = vec4(aPosition, 0.0, 1.0); vUv = (uTransform * vec4(aUv, 0.0, 1.0)).xy; }
        """.trimIndent()
        val prefix = if (external) "#extension GL_OES_EGL_image_external : require\n" else ""
        val sampler = if (external) "samplerExternalOES" else "sampler2D"
        val fragment = prefix + """
            precision highp float;
            uniform $sampler uImage;
            uniform sampler2D uLut;
            uniform float uSize, uColumns, uRows, uStrength, uBrightness;
            uniform int uEncoding;
            uniform vec3 uMin, uMax, uWhiteBalance;
            uniform int uAdjustWhiteBalance;
            // 1: the image holds linear light with sRGB primaries (a RAW development), not sRGB-encoded values.
            uniform int uLinear;
            // The editor's RAW tone, −100..100; linear input only.
            uniform float uHighlights, uShadows;
            uniform mat3 uGamut;
            uniform float uSkin, uSkinInside;
            uniform vec4 uSkinRect;
            uniform vec2 uSkinRadius;
            varying vec2 vUv;
            // Near 1 for skin: a window around skin's blue and red difference, away from black and clipped white.
            float skinTone(vec3 c) {
                float y = dot(c, vec3(0.299, 0.587, 0.114));
                float cb = dot(c, vec3(-0.168736, -0.331264, 0.5));
                float cr = dot(c, vec3(0.5, -0.418688, -0.081312));
                return (1.0 - smoothstep(0.07, 0.11, abs(cb + 0.1))) * (1.0 - smoothstep(0.06, 0.09, abs(cr - 0.1)))
                    * smoothstep(0.08, 0.2, y) * (1.0 - smoothstep(0.92, 0.99, y));
            }
            // An edge-keeping blur over two rings of eight: neighbours unlike this pixel, like an eyelash or a lip line, barely count.
            vec3 softenSkin(vec3 c, vec2 uv) {
                float mask = skinTone(c);
                if (mask <= 0.0) return c;
                vec3 sum = c;
                float total = 1.0;
                for (int i = 0; i < 8; i++) {
                    float a = float(i) * 0.785398;
                    vec2 dir = vec2(cos(a), sin(a));
                    for (int ring = 1; ring <= 2; ring++) {
                        vec2 p = uv + dir * uSkinRadius * (float(ring) * 0.5);
                        if (uSkinInside > 0.5) p = clamp(p, uSkinRect.xy, uSkinRect.zw);
                        vec3 s = texture2D(uImage, p).rgb;
                        vec3 d = s - c;
                        float w = exp(-dot(d, d) * 80.0) * (ring == 1 ? 1.0 : 0.6);
                        sum += s * w;
                        total += w;
                    }
                }
                return mix(c, sum / total, uSkin * mask);
            }
            vec3 decodeSrgb(vec3 v) { return mix(v / 12.92, pow((v + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), v)); }
            vec3 encodeSrgb(vec3 v) { v = max(v, vec3(0.0)); return mix(v * 12.92, 1.055 * pow(v, vec3(1.0/2.4)) - 0.055, step(vec3(0.0031308), v)); }
            // RAW highlights roll off above the knee instead of clipping; the same curve as RawTone.shoulder.
            vec3 shoulder(vec3 x) {
                float knee = ${RawTone.KNEE};
                vec3 soft = knee + (1.0 - knee) * (1.0 - exp(-max(x - knee, 0.0) / (1.0 - knee)));
                return mix(x, soft, step(vec3(knee), x));
            }
            // The same curve as RawTone.toneGain: a factor for linear luminance y, pivoting on mid grey.
            float toneGain(float y) {
                float stops = log2(max(y, 1e-6) / ${RawTone.MID_GREY});
                float s = clamp(-stops / ${RawTone.SHADOW_STOPS}, 0.0, 1.0);
                float h = clamp(stops / ${RawTone.HIGHLIGHT_STOPS}, 0.0, 1.0);
                return exp2(${RawTone.TONE_EV} * (uShadows / 100.0 * s * s * (3.0 - 2.0 * s) + uHighlights / 100.0 * h * h * (3.0 - 2.0 * h)));
            }
            vec3 encodeLog(vec3 v) {
                v = max(v, vec3(0.0));
                if (uEncoding == 1) return mix(8.735631 * v + 0.092864, 0.344676 * log(0.555556 * v + 0.009468) / log(10.0) + 0.790453, step(vec3(0.00089), v));
                return mix(8.799461 * v + 0.092864, 0.245281 * log(5.555556 * v + 0.064829) / log(10.0) + 0.384316, step(vec3(0.000889), v));
            }
            vec3 slice(vec2 rg, float blue) {
                vec2 tile = vec2(mod(blue, uColumns), floor(blue / uColumns));
                vec2 pixel = tile * uSize + rg * (uSize - 1.0) + 0.5;
                return texture2D(uLut, pixel / vec2(uColumns * uSize, uRows * uSize)).rgb;
            }
            void main() {
                vec3 original = texture2D(uImage, vUv).rgb;
                // Skin is softened before the film, so the front picture still shares the back one's colour.
                if (uSkin > 0.0) {
                    bool within = all(greaterThanEqual(vUv, uSkinRect.xy)) && all(lessThanEqual(vUv, uSkinRect.zw));
                    if (within == (uSkinInside > 0.5)) original = softenSkin(original, vUv);
                }
                vec3 adjusted = original;
                vec3 linearLight = vec3(0.0);
                if (uLinear != 0) {
                    linearLight = original * exp2(uBrightness);
                    if (uHighlights != 0.0 || uShadows != 0.0) linearLight *= toneGain(dot(linearLight, vec3(0.2126, 0.7152, 0.0722)));
                    if (uAdjustWhiteBalance != 0) linearLight *= uWhiteBalance;
                    adjusted = clamp(encodeSrgb(shoulder(linearLight)), 0.0, 1.0);
                } else if (uBrightness != 0.0 || uAdjustWhiteBalance != 0) {
                    vec3 linear = decodeSrgb(original) * exp2(uBrightness);
                    if (uAdjustWhiteBalance != 0) linear *= uWhiteBalance;
                    adjusted = clamp(encodeSrgb(linear), 0.0, 1.0);
                }
                if (uSize < 2.0 || uStrength <= 0.0) {
                    gl_FragColor = vec4(adjusted, 1.0);
                    return;
                }
                vec3 inputColor = adjusted;
                // From RAW, F-Log films get the scene's linear light, highlights and all, rather than the decoded picture.
                if (uEncoding != 0) inputColor = encodeLog(uGamut * (uLinear != 0 ? linearLight : decodeSrgb(adjusted)));
                vec3 mapped = adjusted;
                if (uSize > 1.0) {
                    vec3 p = clamp((inputColor - uMin) / (uMax - uMin), 0.0, 1.0);
                    float blue = p.b * (uSize - 1.0);
                    mapped = mix(slice(p.rg, floor(blue)), slice(p.rg, min(floor(blue) + 1.0, uSize - 1.0)), fract(blue));
                    // Experimental Fuji adaptation: assume the LUT output uses display gamma 2.2.
                    if (uEncoding != 0) mapped = encodeSrgb(pow(max(mapped, vec3(0.0)), vec3(2.2)));
                }
                gl_FragColor = vec4(clamp(mix(adjusted, mapped, uStrength), 0.0, 1.0), 1.0);
            }
        """.trimIndent()
        fun compile(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source); GLES30.glCompileShader(shader)
            val status = IntArray(1); GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) { val log = GLES30.glGetShaderInfoLog(shader); GLES30.glDeleteShader(shader); error("濾鏡 shader 編譯失敗：$log") }
            return shader
        }
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertex)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
        program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs); GLES30.glAttachShader(program, fs); GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vs); GLES30.glDeleteShader(fs)
        val status = IntArray(1); GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "無法連結濾鏡 shader：${GLES30.glGetProgramInfoLog(program)}" }
        position = GLES30.glGetAttribLocation(program, "aPosition")
        uv = GLES30.glGetAttribLocation(program, "aUv")
        GLES30.glUseProgram(program)
        GLES30.glUniform1i(uniform("uImage"), 0)
        GLES30.glUniform1i(uniform("uLut"), 1)
        upload(null)
    }

    private fun uniform(name: String) = uniforms.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }

    private fun upload(lut: CubeLut?) {
        val n = lut?.size ?: 2
        columns = ceil(sqrt(n.toDouble())).toInt()
        val rows = ceil(n.toDouble() / columns).toInt()
        val width = columns * n
        val height = rows * n
        val buffer = ByteBuffer.allocateDirect(width * height * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val table = FloatArray(width * height * 4)
        for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
            val dst = (((b / columns) * n + g) * width + (b % columns) * n + r) * 4
            val src = (b * n * n + g * n + r) * 3
            for (c in 0..2) table[dst + c] = lut?.values?.get(src + c) ?: 0f
            table[dst + 3] = 1f
        }
        buffer.put(table).position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutTexture)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, width, height, 0, GLES30.GL_RGBA, GLES30.GL_FLOAT, buffer)
        check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "GPU 不支援此 LUT 格式" }
        uploaded = lut
    }

    /** [skin] softens skin in the front camera's part of a back-and-front frame; null leaves the picture as it is. */
    fun draw(image: Int, width: Int, height: Int, settings: FilterSettings, transform: FloatArray = identity,
        viewportX: Int = 0, viewportY: Int = 0, skin: SkinPass? = null, linear: Boolean = false) {
        if (uploaded !== settings.lut) grainTrace("Grain.lut.upload") { upload(settings.lut) }
        GLES30.glViewport(viewportX, viewportY, width, height)
        GLES30.glUseProgram(program)
        vertices.position(0); GLES30.glVertexAttribPointer(position, 2, GLES30.GL_FLOAT, false, 16, vertices)
        vertices.position(2); GLES30.glVertexAttribPointer(uv, 2, GLES30.GL_FLOAT, false, 16, vertices)
        GLES30.glEnableVertexAttribArray(position); GLES30.glEnableVertexAttribArray(uv)
        GLES30.glUniformMatrix4fv(uniform("uTransform"), 1, false, transform, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(if (external) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D, image)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutTexture)
        if (appliedSettings != settings) {
            val n = settings.lut?.size ?: 0
            GLES30.glUniform1f(uniform("uSize"), n.toFloat())
            GLES30.glUniform1f(uniform("uColumns"), columns.toFloat())
            GLES30.glUniform1f(uniform("uRows"), if (n == 0) 1f else ceil(n.toDouble() / columns).toFloat())
            GLES30.glUniform1f(uniform("uStrength"), settings.strength.coerceIn(0f, 1f))
            GLES30.glUniform1f(uniform("uBrightness"), settings.brightnessEv)
            GLES30.glUniform1f(uniform("uHighlights"), settings.highlights)
            GLES30.glUniform1f(uniform("uShadows"), settings.shadows)
            GLES30.glUniform1i(uniform("uAdjustWhiteBalance"), if (settings.warmth == 0f && settings.tint == 0f) 0 else 1)
            GLES30.glUniform3fv(uniform("uWhiteBalance"), 1, WhiteBalanceColorMath.gains(settings.warmth, settings.tint), 0)
            GLES30.glUniform1i(uniform("uEncoding"), if (settings.lut == null) 0 else settings.encoding.ordinal)
            GLES30.glUniform3fv(uniform("uMin"), 1, settings.lut?.domainMin ?: defaultMin, 0)
            GLES30.glUniform3fv(uniform("uMax"), 1, settings.lut?.domainMax ?: defaultMax, 0)
            GLES30.glUniformMatrix3fv(uniform("uGamut"), 1, false, ColorMatrices.forEncoding(settings.encoding), 0)
            appliedSettings = settings
        }
        GLES30.glUniform1i(uniform("uLinear"), if (linear) 1 else 0)
        GLES30.glUniform1f(uniform("uSkin"), skin?.strength ?: 0f)
        if (skin != null) {
            GLES30.glUniform1f(uniform("uSkinInside"), if (skin.inside) 1f else 0f)
            GLES30.glUniform4fv(uniform("uSkinRect"), 1, skin.rect, 0)
            GLES30.glUniform2fv(uniform("uSkinRadius"), 1, skin.radius, 0)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(position); GLES30.glDisableVertexAttribArray(uv)
        check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "GPU 濾鏡處理失敗" }
    }

    /**
     * Films [crop] of a full-size [input] texture into a bitmap, one 1024 tile at a time. [linear] input is a RAW
     * development (linear light, sRGB primaries). Tiles sample the whole texture, so they meet without seams.
     */
    fun renderTiles(input: Int, inputWidth: Int, inputHeight: Int, crop: PhotoCrop, settings: FilterSettings, linear: Boolean): Bitmap {
        val max = IntArray(1); GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, max, 0)
        val tileSize = minOf(1024, max[0])
        require(tileSize > 0 && crop.width > 0 && crop.height > 0) { "GPU 無法處理圖片" }
        val result = Bitmap.createBitmap(crop.width, crop.height, Bitmap.Config.ARGB_8888)
        val readback = RgbaReadback(minOf(tileSize, crop.width) * minOf(tileSize, crop.height))
        val output = texture(GLES30.GL_TEXTURE_2D)
        val fb = IntArray(1); GLES30.glGenFramebuffers(1, fb, 0)
        val transform = FloatArray(16)
        try {
            for (top in 0 until crop.height step tileSize) for (left in 0 until crop.width step tileSize) {
                val w = minOf(tileSize, crop.width - left); val h = minOf(tileSize, crop.height - top)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, output)
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fb[0])
                GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, output, 0)
                check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE)
                // The tile's 0..1 UV maps onto its own pixels of the input; each pixel centre lands on a texel centre.
                Matrix.setIdentityM(transform, 0)
                transform[0] = w.toFloat() / inputWidth; transform[5] = h.toFloat() / inputHeight
                transform[12] = (crop.left + left).toFloat() / inputWidth; transform[13] = (crop.top + top).toFloat() / inputHeight
                grainTrace("Grain.photo.tile.draw") { draw(input, w, h, settings, transform, linear = linear) }
                readback.pixels.clear()
                grainTrace("Grain.photo.tile.readback") { GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, readback.pixels) }
                result.setPixels(readback.decode(w * h), 0, w, left, top, w, h)
            }
            return result
        } catch (e: Throwable) { result.recycle(); throw e }
        finally { GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0); GLES30.glDeleteFramebuffers(1, fb, 0); GLES30.glDeleteTextures(1, intArrayOf(output), 0) }
    }

    /** Renders [crop] of [input] ([inputWidth] × [inputHeight]) scaled to [width] × [height] into a bitmap. */
    fun renderScaled(input: Int, inputWidth: Int, inputHeight: Int, crop: PhotoCrop, width: Int, height: Int,
        settings: FilterSettings, linear: Boolean): Bitmap {
        val max = IntArray(1); GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, max, 0)
        require(width > 0 && height > 0 && inputWidth > 0 && inputHeight > 0 && crop.width > 0 && crop.height > 0 &&
            width <= max[0] && height <= max[0]) { "GPU 無法處理圖片" }
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val readback = RgbaReadback(width * height)
        val output = texture(GLES30.GL_TEXTURE_2D)
        val fb = IntArray(1); GLES30.glGenFramebuffers(1, fb, 0)
        val transform = FloatArray(16)
        try {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, output)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fb[0])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, output, 0)
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE)
            Matrix.setIdentityM(transform, 0)
            transform[0] = crop.width.toFloat() / inputWidth; transform[5] = crop.height.toFloat() / inputHeight
            transform[12] = crop.left.toFloat() / inputWidth; transform[13] = crop.top.toFloat() / inputHeight
            draw(input, width, height, settings, transform, linear = linear)
            readback.pixels.clear()
            GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, readback.pixels)
            result.setPixels(readback.decode(width * height), 0, width, 0, 0, width, height)
            return result
        } catch (e: Throwable) { result.recycle(); throw e }
        finally { GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0); GLES30.glDeleteFramebuffers(1, fb, 0); GLES30.glDeleteTextures(1, intArrayOf(output), 0) }
    }

    override fun close() { GLES30.glDeleteTextures(1, intArrayOf(lutTexture), 0); GLES30.glDeleteProgram(program) }

    companion object {
        fun texture(target: Int): Int {
            val ids = IntArray(1); GLES30.glGenTextures(1, ids, 0); GLES30.glBindTexture(target, ids[0])
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            return ids[0]
        }

        /** Tile export avoids a full-resolution input/output pair of GPU textures. */
        fun apply(bitmap: Bitmap, settings: FilterSettings): Bitmap {
            if (settings.isNoOp) return bitmap
            EglCore().use {
                LutRenderer(false).use { renderer ->
                    val max = IntArray(1); GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, max, 0)
                    val tileSize = minOf(1024, max[0])
                    require(tileSize > 0) { "GPU 無法處理圖片" }
                    val result = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
                    val readback = RgbaReadback(minOf(tileSize, bitmap.width) * minOf(tileSize, bitmap.height))
                    val input = texture(GLES30.GL_TEXTURE_2D)
                    val output = texture(GLES30.GL_TEXTURE_2D)
                    val fb = IntArray(1); GLES30.glGenFramebuffers(1, fb, 0)
                    try {
                        for (top in 0 until bitmap.height step tileSize) for (left in 0 until bitmap.width step tileSize) {
                            val w = minOf(tileSize, bitmap.width - left); val h = minOf(tileSize, bitmap.height - top)
                            val tile = Bitmap.createBitmap(bitmap, left, top, w, h)
                            GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input)
                            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, tile, 0)
                            if (tile !== bitmap) tile.recycle()
                            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, output)
                            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
                            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fb[0])
                            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, output, 0)
                            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE)
                            grainTrace("Grain.photo.tile.draw") { renderer.draw(input, w, h, settings) }
                            readback.pixels.clear()
                            grainTrace("Grain.photo.tile.readback") { GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, readback.pixels) }
                            // Input row zero maps to FBO row zero; readback retains bitmap row order.
                            val colors = grainTrace("Grain.photo.tile.unpack") { readback.decode(w * h) }
                            result.setPixels(colors, 0, w, left, top, w, h)
                        }
                        return result
                    } catch (e: Throwable) { result.recycle(); throw e }
                    finally { GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0); GLES30.glDeleteFramebuffers(1, fb, 0); GLES30.glDeleteTextures(2, intArrayOf(input, output), 0) }
                }
            }
        }
    }
}
