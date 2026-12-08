package tw.luma.camera.raw

import android.opengl.GLES30
import tw.luma.camera.camera.PhotoCrop
import tw.luma.camera.performance.grainTrace
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The RAW development passes on the GPU, following [RawReference]:
 * A demosaic + white balance, B denoise (two passes), C colour + lens warp + upright, each into a whole-frame RGBA16F
 * texture. Runs on the thread whose EGL context is current. At most two full-size float textures exist at once.
 */
internal class RawDeveloper : AutoCloseable {
    /** Linear light, sRGB primaries, upright; [texture] belongs to the caller, who deletes it. */
    class Output(val texture: Int, val width: Int, val height: Int)

    private val demosaic = program(DEMOSAIC)
    private val denoiseRows = program(DENOISE_ROWS)
    private val denoiseColumns = program(DENOISE_COLUMNS)
    private val color = program(COLOR)
    private val framebuffer = IntArray(1).also { GLES30.glGenFramebuffers(1, it, 0) }[0]
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
    }

    /** One whole-frame RGBA16F image between passes; [texture] belongs to the caller, who deletes it. */
    class Stage(val texture: Int, val width: Int, val height: Int)

    /**
     * [binned] develops a half-size image (each 2×2 block becomes one pixel) for the editor preview; [maxPixels] then
     * caps the output size. Throws when the GPU cannot hold or render the image.
     */
    fun develop(raw: DngRaw, t: RawTransform, denoise: Int, binned: Boolean = false, maxPixels: Int? = null): Output {
        var bayer = 0
        var image: Stage? = null
        try {
            bayer = upload(raw)
            image = demosaic(bayer, raw, t, binned)
            delete(bayer)
            bayer = 0
            // In place, so no more than two full-size float textures exist at once.
            image = denoise(image, raw, denoise, binned, keepInput = false)
            return color(image, raw, t, maxPixels)
        } finally {
            if (bayer != 0) delete(bayer)
            image?.let { delete(it.texture) }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /** Checks this GPU can develop [raw] and uploads its sensor values as an integer texture. */
    fun upload(raw: DngRaw): Int {
        checkSupport(max(raw.width, raw.height))
        return grainTrace("Grain.raw.upload") { bayerTexture(raw) }
    }

    /** Pass A: demosaic (or 2×2 bin) and white balance, from the [upload]ed sensor values. */
    fun demosaic(bayer: Int, raw: DngRaw, t: RawTransform, binned: Boolean): Stage {
        val width = if (binned) raw.width / 2 else raw.width
        val height = if (binned) raw.height / 2 else raw.height
        val image = floatTexture(width, height)
        try { grainTrace("Grain.raw.demosaic") { runDemosaic(bayer, raw, t, binned, image, width, height) } }
        catch (e: Throwable) { delete(image); throw e }
        finally { GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0) }
        return Stage(image, width, height)
    }

    /**
     * Pass B at [strength] (0–100). Returns [input] itself when that filters nothing; otherwise filters into [input]
     * unless [keepInput], when the result is a new texture and [input] is left as it was.
     */
    fun denoise(input: Stage, raw: DngRaw, strength: Int, binned: Boolean, keepInput: Boolean): Stage {
        val params = RawDenoise.params(strength, if (binned) 2 else 1)
        if (params.lumaSigma <= 0f && params.chromaRadius <= 0f) return input
        val rows = floatTexture(input.width, input.height)
        var output = 0
        try {
            output = if (keepInput) floatTexture(input.width, input.height) else input.texture
            grainTrace("Grain.raw.denoise") {
                runDenoiseRows(input.texture, rows, input.width, input.height, params, RawDenoise.noiseModel(raw.noiseProfile))
                runDenoiseColumns(rows, output, input.width, input.height, params)
            }
            return Stage(output, input.width, input.height)
        } catch (e: Throwable) {
            if (keepInput && output != 0) delete(output)
            throw e
        } finally {
            delete(rows)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /** Pass C: colour, lens warp and upright, scaled down to at most [maxPixels]; [input] is left as it was. */
    fun color(input: Stage, raw: DngRaw, t: RawTransform, maxPixels: Int?): Output {
        val (uprightWidth, uprightHeight) = RawGeometry.uprightSize(raw.orientation, input.width, input.height)
        val scale = maxPixels?.let { min(1.0, sqrt(it.toDouble() / (uprightWidth.toLong() * uprightHeight))) } ?: 1.0
        val outWidth = max(1, floor(uprightWidth * scale).toInt())
        val outHeight = max(1, floor(uprightHeight * scale).toInt())
        val output = floatTexture(outWidth, outHeight)
        try { grainTrace("Grain.raw.color") { runColor(input.texture, input.width, input.height, raw, t, output, outWidth, outHeight) } }
        catch (e: Throwable) { delete(output); throw e }
        finally { GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0) }
        return Output(output, outWidth, outHeight)
    }

    fun delete(texture: Int) = GLES30.glDeleteTextures(1, intArrayOf(texture), 0)

    /** The output's linear values, row 0 first, RGBA float, in a direct native-order buffer ready to upload again. */
    /** The [crop] of [output], row 0 being the picture's top as everywhere here. */
    fun readLinear(output: Output, crop: PhotoCrop = PhotoCrop(0, 0, output.width, output.height)): FloatBuffer {
        val pixels = ByteBuffer.allocateDirect(crop.width * crop.height * 16).order(ByteOrder.nativeOrder())
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
        try {
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, output.texture, 0)
            GLES30.glReadPixels(crop.left, crop.top, crop.width, crop.height, GLES30.GL_RGBA, GLES30.GL_FLOAT, pixels)
            checkGl("read")
        } finally { GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0) }
        return pixels.asFloatBuffer()
    }

    override fun close() {
        GLES30.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
        listOf(demosaic, denoiseRows, denoiseColumns, color).forEach { GLES30.glDeleteProgram(it) }
    }

    private fun checkSupport(longest: Int) {
        val size = IntArray(1); GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, size, 0)
        val count = IntArray(1); GLES30.glGetIntegerv(GLES30.GL_NUM_EXTENSIONS, count, 0)
        val extensions = (0 until count[0]).mapNotNull { GLES30.glGetStringi(GLES30.GL_EXTENSIONS, it) }.toSet()
        check(size[0] >= longest && ("GL_EXT_color_buffer_float" in extensions || "GL_EXT_color_buffer_half_float" in extensions)) {
            "此裝置 GPU 不支援 RAW 顯影"
        }
    }

    private fun checkGl(step: String) {
        when (val error = GLES30.glGetError()) {
            GLES30.GL_NO_ERROR -> Unit
            GLES30.GL_OUT_OF_MEMORY -> throw IllegalStateException("GPU 記憶體不足，無法顯影 RAW（$step）")
            else -> throw IllegalStateException("GPU RAW 顯影失敗（$step，0x${Integer.toHexString(error)}）")
        }
    }

    private fun bayerTexture(raw: DngRaw): Int {
        val ids = IntArray(1); GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        // Integer textures are read with texelFetch only and must not be filtered.
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
        raw.pixels.position(0)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R16UI, raw.width, raw.height, 0, GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_SHORT, raw.pixels)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        checkGl("upload")
        return ids[0]
    }

    private fun floatTexture(w: Int, h: Int): Int {
        val ids = IntArray(1); GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA16F, w, h)
        checkGl("allocate ${w}×$h")
        return ids[0]
    }

    private fun pass(program: Int, input: Int, inputTarget: Int, output: Int, w: Int, h: Int, step: String, uniforms: () -> Unit) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, output, 0)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "此裝置 GPU 不支援 RAW 顯影" }
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(inputTarget, input)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uImage"), 0)
        uniforms()
        val position = GLES30.glGetAttribLocation(program, "aPosition")
        quad.position(0)
        GLES30.glVertexAttribPointer(position, 2, GLES30.GL_FLOAT, false, 8, quad)
        GLES30.glEnableVertexAttribArray(position)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(position)
        // Wait here so a large frame's GPU time and any failure belong to this step.
        GLES30.glFinish()
        checkGl(step)
    }

    private fun u(program: Int, name: String) = GLES30.glGetUniformLocation(program, name)

    private fun runDemosaic(bayer: Int, raw: DngRaw, t: RawTransform, binned: Boolean, output: Int, w: Int, h: Int) =
        pass(demosaic, bayer, GLES30.GL_TEXTURE_2D, output, w, h, "demosaic") {
            GLES30.glUniform2i(u(demosaic, "uSize"), raw.width, raw.height)
            GLES30.glUniform1iv(u(demosaic, "uCfa"), 4, IntArray(4) { raw.cfa.colorAt(it and 1, it shr 1) }, 0)
            GLES30.glUniform1fv(u(demosaic, "uBlack"), 4, raw.blackLevel, 0)
            GLES30.glUniform1f(u(demosaic, "uWhite"), raw.whiteLevel.toFloat())
            GLES30.glUniformMatrix3fv(u(demosaic, "uInverseCalibration"), 1, true, t.inverseCalibration, 0)
            GLES30.glUniform3fv(u(demosaic, "uGains"), 1, t.gains, 0)
            GLES30.glUniform1i(u(demosaic, "uBinned"), if (binned) 1 else 0)
        }

    private fun runDenoiseRows(input: Int, output: Int, w: Int, h: Int, p: RawDenoise.Params, noise: Pair<Float, Float>) =
        pass(denoiseRows, input, GLES30.GL_TEXTURE_2D, output, w, h, "denoise rows") {
            GLES30.glUniform1f(u(denoiseRows, "uLumaSigma"), p.lumaSigma)
            GLES30.glUniform2f(u(denoiseRows, "uNoise"), noise.first, noise.second)
            chromaKernel(denoiseRows, p)
        }

    private fun runDenoiseColumns(input: Int, output: Int, w: Int, h: Int, p: RawDenoise.Params) =
        pass(denoiseColumns, input, GLES30.GL_TEXTURE_2D, output, w, h, "denoise columns") { chromaKernel(denoiseColumns, p) }

    /** The normalised Gaussian taps of [RawReference.denoise], radius at most 12. */
    private fun chromaKernel(program: Int, p: RawDenoise.Params) {
        val radius = if (p.chromaRadius > 0f) min(12, ceil(2 * p.chromaRadius).toInt()) else 0
        val taps = FloatArray(25)
        if (radius == 0) taps[0] = 1f
        else {
            for (i in 0..2 * radius) taps[i] = exp(-((i - radius) * (i - radius)) / (2 * p.chromaRadius * p.chromaRadius))
            val total = taps.sum()
            for (i in taps.indices) taps[i] /= total
        }
        GLES30.glUniform1i(u(program, "uRadius"), radius)
        GLES30.glUniform1fv(u(program, "uTaps"), 25, taps, 0)
    }

    private fun runColor(input: Int, w: Int, h: Int, raw: DngRaw, t: RawTransform, output: Int, outWidth: Int, outHeight: Int) =
        pass(color, input, GLES30.GL_TEXTURE_2D, output, outWidth, outHeight, "color") {
            GLES30.glUniform2f(u(color, "uSourceSize"), w.toFloat(), h.toFloat())
            GLES30.glUniform2f(u(color, "uOutSize"), outWidth.toFloat(), outHeight.toFloat())
            GLES30.glUniformMatrix3fv(u(color, "uUpright"), 1, true, RawGeometry.uprightToStored(raw.orientation), 0)
            GLES30.glUniformMatrix3fv(u(color, "uToSrgb"), 1, true, t.toLinearSrgb, 0)
            GLES30.glUniform1f(u(color, "uExposure"), RawTone.exposureScale(raw.baselineExposure))
            val warp = raw.warp
            GLES30.glUniform1i(u(color, "uWarp"), if (warp == null) 0 else 1)
            if (warp != null) {
                val cx = warp.centerX * w
                val cy = warp.centerY * h
                val m = max(max(hypot(cx, cy), hypot(w - cx, cy)), max(hypot(cx, h - cy), hypot(w - cx, h - cy)))
                GLES30.glUniform2f(u(color, "uWarpCenter"), cx.toFloat(), cy.toFloat())
                GLES30.glUniform1f(u(color, "uWarpScale"), m.toFloat())
                // One plane per colour; fewer planes reuse the last, as RawGeometry.warpSource does.
                val k = FloatArray(18) { i -> warp.planes[min(i / 6, warp.planes.lastIndex)][i % 6].toFloat() }
                GLES30.glUniform1fv(u(color, "uWarpK"), 18, k, 0)
            }
        }

    private fun program(fragment: String): Int {
        fun compile(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source); GLES30.glCompileShader(shader)
            val status = IntArray(1); GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) { val log = GLES30.glGetShaderInfoLog(shader); GLES30.glDeleteShader(shader); error("RAW shader 編譯失敗：$log") }
            return shader
        }
        val vs = compile(GLES30.GL_VERTEX_SHADER, VERTEX)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragment)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs); GLES30.glAttachShader(program, fs); GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vs); GLES30.glDeleteShader(fs)
        val status = IntArray(1); GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { "無法連結 RAW shader：${GLES30.glGetProgramInfoLog(program)}" }
        return program
    }

    private companion object {
        const val VERTEX = """#version 300 es
in vec2 aPosition;
void main() { gl_Position = vec4(aPosition, 0.0, 1.0); }
"""

        /** Output row 0 is sensor row 0, as everywhere in this pipeline (texture v = 0 is the image's first row). */
        const val DEMOSAIC = """#version 300 es
precision highp float;
precision highp int;
precision highp usampler2D;
uniform usampler2D uImage;
uniform ivec2 uSize;
uniform int uCfa[4];
uniform float uBlack[4];
uniform float uWhite;
uniform mat3 uInverseCalibration;
uniform vec3 uGains;
uniform int uBinned;
out vec4 outColor;

int site(ivec2 p) { return (p.y & 1) * 2 + (p.x & 1); }
int mirror(int i, int n) { if (i < 0) i = -i; if (i >= n) i = 2 * (n - 1) - i; return i; }
float v(ivec2 p) {
    p = ivec2(mirror(p.x, uSize.x), mirror(p.y, uSize.y));
    float black = uBlack[site(p)];
    return max(0.0, (float(texelFetch(uImage, p, 0).r) - black) / (uWhite - black));
}
float at(ivec2 p, int dx, int dy) { return v(p + ivec2(dx, dy)); }

void main() {
    ivec2 q = ivec2(gl_FragCoord.xy);
    vec3 cam;
    if (uBinned != 0) {
        ivec2 p = q * 2;
        cam = vec3(0.0);
        for (int i = 0; i < 4; i++) {
            ivec2 s = p + ivec2(i & 1, i >> 1);
            int c = uCfa[site(s)];
            cam[c] += c == 1 ? 0.5 * v(s) : v(s);
        }
    } else {
        ivec2 p = q;
        float c0 = v(p);
        int c = uCfa[site(p)];
        float n1 = at(p, 0, -1), s1 = at(p, 0, 1), w1 = at(p, -1, 0), e1 = at(p, 1, 0);
        float n2 = at(p, 0, -2), s2 = at(p, 0, 2), w2 = at(p, -2, 0), e2 = at(p, 2, 0);
        float diagonals = at(p, -1, -1) + at(p, 1, -1) + at(p, -1, 1) + at(p, 1, 1);
        cam[c] = c0;
        if (c == 1) {
            float row = (5.0 * c0 + 4.0 * (w1 + e1) - (w2 + e2) - diagonals + 0.5 * (n2 + s2)) / 8.0;
            float column = (5.0 * c0 + 4.0 * (n1 + s1) - (n2 + s2) - diagonals + 0.5 * (w2 + e2)) / 8.0;
            cam[uCfa[site(p + ivec2(1, 0))]] = row;
            cam[uCfa[site(p + ivec2(0, 1))]] = column;
        } else {
            cam[1] = (4.0 * c0 + 2.0 * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) / 8.0;
            cam[2 - c] = (6.0 * c0 + 2.0 * diagonals - 1.5 * (n2 + s2 + w2 + e2)) / 8.0;
        }
    }
    outColor = vec4(min(uGains * (uInverseCalibration * cam), vec3(1.0)), 1.0);
}
"""

        /** Luma bilateral 5×5 and the horizontal half of the chroma Gaussian. Out: filtered Y, R−G, B−G. Edges clamp. */
        const val DENOISE_ROWS = """#version 300 es
precision highp float;
precision highp int;
uniform sampler2D uImage;
uniform float uLumaSigma;
uniform vec2 uNoise;
uniform int uRadius;
uniform float uTaps[25];
out vec4 outColor;

vec3 rgb(ivec2 p) { return texelFetch(uImage, clamp(p, ivec2(0), textureSize(uImage, 0) - 1), 0).rgb; }
float luma(vec3 c) { return (c.r + 2.0 * c.g + c.b) / 4.0; }

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    float center = luma(rgb(p));
    float y = center;
    if (uLumaSigma > 0.0) {
        float range = max(1e-6, uLumaSigma * sqrt(max(0.0, uNoise.x * max(center, 0.0) + uNoise.y)));
        float sum = 0.0;
        float weights = 0.0;
        for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
            float value = luma(rgb(p + ivec2(dx, dy)));
            float d = value - center;
            float w = exp(-float(dx * dx + dy * dy) / 4.5) * exp(-(d * d) / (2.0 * range * range));
            sum += w * value;
            weights += w;
        }
        y = sum / weights;
    }
    vec2 chroma = vec2(0.0);
    for (int i = 0; i <= 2 * uRadius; i++) {
        vec3 c = rgb(p + ivec2(i - uRadius, 0));
        chroma += uTaps[i] * vec2(c.r - c.g, c.b - c.g);
    }
    outColor = vec4(y, chroma, 1.0);
}
"""

        /** The vertical half of the chroma Gaussian, then back to RGB. */
        const val DENOISE_COLUMNS = """#version 300 es
precision highp float;
precision highp int;
uniform sampler2D uImage;
uniform int uRadius;
uniform float uTaps[25];
out vec4 outColor;

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    ivec2 last = textureSize(uImage, 0) - 1;
    float y = texelFetch(uImage, p, 0).r;
    vec2 chroma = vec2(0.0);
    for (int i = 0; i <= 2 * uRadius; i++) chroma += uTaps[i] * texelFetch(uImage, clamp(p + ivec2(0, i - uRadius), ivec2(0), last), 0).gb;
    float g = y - (chroma.x + chroma.y) / 4.0;
    outColor = vec4(chroma.x + g, g, chroma.y + g, 1.0);
}
"""

        /** Upright output pixel → stored position → WarpRectilinear source (per colour) → linear sRGB. */
        const val COLOR = """#version 300 es
precision highp float;
precision highp int;
uniform sampler2D uImage;
uniform vec2 uSourceSize;
uniform vec2 uOutSize;
uniform mat3 uUpright;
uniform mat3 uToSrgb;
uniform float uExposure;
uniform int uWarp;
uniform vec2 uWarpCenter;
uniform float uWarpScale;
uniform float uWarpK[18];
out vec4 outColor;

vec2 warp(vec2 s, int plane) {
    int k = plane * 6;
    vec2 d = (s - uWarpCenter) / uWarpScale;
    float r2 = dot(d, d);
    float f = uWarpK[k] + r2 * (uWarpK[k + 1] + r2 * (uWarpK[k + 2] + r2 * uWarpK[k + 3]));
    float kt0 = uWarpK[k + 4];
    float kt1 = uWarpK[k + 5];
    return uWarpCenter + uWarpScale * vec2(
        f * d.x + kt0 * 2.0 * d.x * d.y + kt1 * (r2 + 2.0 * d.x * d.x),
        f * d.y + kt1 * 2.0 * d.x * d.y + kt0 * (r2 + 2.0 * d.y * d.y));
}

void main() {
    vec2 upright = gl_FragCoord.xy / uOutSize;
    vec2 stored = (uUpright * vec3(upright, 1.0)).xy * uSourceSize;
    vec3 c;
    if (uWarp != 0) {
        c = vec3(texture(uImage, warp(stored, 0) / uSourceSize).r,
                 texture(uImage, warp(stored, 1) / uSourceSize).g,
                 texture(uImage, warp(stored, 2) / uSourceSize).b);
    } else {
        c = texture(uImage, stored / uSourceSize).rgb;
    }
    outColor = vec4(uToSrgb * c * uExposure, 1.0);
}
"""
    }
}
