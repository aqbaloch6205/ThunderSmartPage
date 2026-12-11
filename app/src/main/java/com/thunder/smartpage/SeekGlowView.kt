package com.thunder.smartpage

/**
 * The now playing line, drawn by an AGSL shader and moved every frame from the player's own clock (position + elapsed time x speed),
 * so it glides instead of stepping. Light physics: a capsule track, a played part that is faint at the start and white-hot at the head,
 * a crisp flare cone streaming BACK from the head in the cover's colour (a point far behind, full height at the head), and the played
 * bar ends in a square cut at the head, like ColorOS.
 */
internal class SeekGlowView(ctx: android.content.Context) : android.view.View(ctx) {

    private val shader = android.graphics.RuntimeShader(AGSL)
    private val paint = android.graphics.Paint().apply { shader = this@SeekGlowView.shader }
    private val density = resources.displayMetrics.density

    private var pos = 0L
    private var at = 0L
    private var speed = 1f
    private var dur = 0L
    private var playing = false
    private var acc = floatArrayOf(1f, 0.92f, 0.84f)

    private var shown = 0f      // the progress on screen
    private var alive = 0.5f    // flare strength on screen (dimmer while paused)
    private var lastNs = 0L
    private var snap = true

    /** Position [position] ms was true at [at] (SystemClock.elapsedRealtime()). */
    fun setState(position: Long, at: Long, speed: Float, duration: Long, playing: Boolean, accent: Int) {
        if (duration != dur) snap = true
        pos = position; this.at = at; this.speed = if (speed > 0f) speed else 1f; dur = duration; this.playing = playing
        acc = floatArrayOf(android.graphics.Color.red(accent) / 255f, android.graphics.Color.green(accent) / 255f, android.graphics.Color.blue(accent) / 255f)
        postInvalidateOnAnimation()
    }

    private fun target(): Float {
        if (dur <= 0L) return 0f
        val p = if (playing) pos + ((android.os.SystemClock.elapsedRealtime() - at) * speed).toLong() else pos
        return (p.toFloat() / dur).coerceIn(0f, 1f)
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); lastNs = 0L }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0f else ((now - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = now
        val t = target()
        // ease toward the true position: hides the small corrections when the player reports, and a seek / song change just snaps
        if (snap || kotlin.math.abs(t - shown) * dur > 2500f) { shown = t; snap = false }
        else shown += (t - shown) * (1f - kotlin.math.exp(-dt * 9f))
        val wantAlive = if (playing) 1f else 0.45f
        alive += (wantAlive - alive) * (1f - kotlin.math.exp(-dt * 6f))

        shader.setFloatUniform("res", w.toFloat(), h.toFloat())
        shader.setFloatUniform("prog", shown)
        shader.setFloatUniform("acc", acc[0], acc[1], acc[2])
        shader.setFloatUniform("d", density)
        shader.setFloatUniform("time", (now / 1_000_000L % 100_000L) / 1000f)
        shader.setFloatUniform("alive", alive)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        if (playing || kotlin.math.abs(t - shown) > 0.0004f || kotlin.math.abs(wantAlive - alive) > 0.01f) postInvalidateOnAnimation()
        else lastNs = 0L
    }

    private companion object {
        const val AGSL = """
uniform float2 res;
uniform float prog;
uniform float3 acc;
uniform float d;
uniform float time;
uniform float alive;

half4 over(half4 s, half4 b) { return s + b * (1.0 - s.a); }

half4 main(float2 p) {
    float cy = res.y * 0.5;
    float th = 1.8 * d;
    float x0 = th;
    float x1 = res.x - th;
    float hx = x0 + (x1 - x0) * prog;

    // track: a faint capsule
    float dtr = length(p - float2(clamp(p.x, x0, x1), cy)) - th;
    float ta = clamp(0.5 - dtr, 0.0, 1.0) * 0.26;
    half4 o = half4(ta, ta, ta, ta);
    if (prog <= 0.0) return o;

    float3 hot = mix(acc, float3(1.0), 0.45);
    float dx = hx - p.x;
    float dy = abs(p.y - cy);

    // flare, as ColorOS draws it: not a beam but the bar itself catching light. A soft sleeve of light hugs the played bar, thickest right
    // at the head (where it stops square) and thinning to nothing about 55 dp back; brightest at the head, fading with distance.
    float L = 56.0 * d;
    float H = 6.5 * d;
    float u = clamp(dx / L, 0.0, 1.0);
    float hh = max(H * pow(1.0 - u, 0.8), 0.6 * d);
    float inside = clamp(dx + 0.5, 0.0, 1.0) * (1.0 - step(L, dx));
    float prof = exp(-2.2 * (dy * dy) / (hh * hh));
    float fl = inside * prof * pow(1.0 - u, 1.3) * 0.8 * alive * (1.0 + 0.02 * sin(time * 2.0 + dx * 0.05));
    float3 fc = mix(acc, float3(1.0), 0.3);
    o = over(half4(half3(fc * fl), fl), o);

    // played bar: rounded at the start, a square cut at the head; faint at the start, white at the head
    float dpl = length(p - float2(clamp(p.x, x0, hx), cy)) - th;
    float pa = clamp(0.5 - dpl, 0.0, 1.0) * clamp(dx + 0.5, 0.0, 1.0);
    float t = clamp((p.x - x0) / max(hx - x0, 1.0), 0.0, 1.0);
    float3 pc = mix(hot, float3(1.0), smoothstep(0.35, 1.0, t));
    float a = pa * mix(0.12, 1.0, smoothstep(0.0, 0.7, t));
    o = over(half4(half3(pc * a), a), o);

    o = clamp(o, 0.0, 1.0);
    return half4(min(o.rgb, half3(o.a)), o.a);
}
"""
    }
}
