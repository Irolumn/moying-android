package com.moying.app

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi

// A small, repeatable velocity texture travels with the dye. Sampling in material
// coordinates preserves a filament from frame to frame instead of flickering noise.
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class InkPigment {
    private val field = RuntimeShader(PIGMENT_FIELD)
    private val paint = Paint().apply { shader = field }

    init {
        val random = java.util.Random(764L)
        val data = IntArray(128 * 128) { random.nextInt() or (0xff shl 24) }
        val velocity = Bitmap.createBitmap(data, 128, 128, Bitmap.Config.ARGB_8888)
        field.setInputShader("velocity", BitmapShader(velocity, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        })
    }

    fun draw(canvas: Canvas, w: Float, h: Float, t: Float) {
        field.setFloatUniform("viewport", w, h)
        field.setFloatUniform("time", t)
        canvas.drawRect(-w*.5f, -h*.5f, w*.5f, h*.5f, paint)
    }
}

private const val PIGMENT_FIELD = """
uniform float2 viewport;
uniform float time;
uniform shader velocity;

float2 flow(float2 p) {
    return float2(velocity.eval(p).rg) - 0.5;
}
float2 rotateFlow(float2 p, float a) {
    float s = sin(a), c = cos(a);
    return float2(c*p.x - s*p.y, s*p.x + c*p.y);
}
half4 main(float2 pos) {
    float edge = min(viewport.x, viewport.y);
    float2 v = pos / sqrt(viewport * edge);
    float r = length(v);
    // The four pressure fronts accelerate toward the central vortex. A travelling
    // perturbation gives each incoming jet its own path, width and arrival time.
    float angle = 3.18*r - 0.87*time - 1.06 + 0.22*sin(r*7.0 + time*5.1 + v.y*2.8);
    float2 q = rotateFlow(v, angle);
    float2 axis = abs(q.x) > abs(q.y) ? q : float2(q.y,-q.x);
    float k = (abs(q.x) > abs(q.y) ? 0.0 : 1.0) + (axis.x > 0.0 ? 0.0 : 2.0);
    float p = time - k*.034;
    float front = 0.965*(1.0 - smoothstep(-.15,.69,p));
    float back = 1.21*(1.0 - smoothstep(.19,1.04,p));
    if (r > back + .10 || r < front - .13 || p < -.05) return half4(0);
    float travel = r + p * 1.42;
    float along = clamp((r - front)/max(.015, back - front), 0.0, 1.0);
    float bend = 0.059*sin(travel*8.45 + k*3.12) + 0.025*cos(travel*13.0 - 6.0*p + k);
    float crossJet = axis.y + bend * smoothstep(.01,.32,r);
    float2 uv = float2(travel*7.5 + 19.0*k, crossJet*9.0 + 7.0*k);
    float2 eddy = flow(uv);
    float2 drift = rotateFlow(flow(uv*2.2 + 1.35*eddy), eddy.x*3.6);
    float grain = flow(uv*6.0 + drift*2.1 + eddy*2.8).y;
    float curl = eddy.x + .56*drift.y + .25*grain;
    float width = (.052 + .015*sin(k*3.1 + 11.0*travel) + .022*eddy.y) *
        (1.0 + .64*exp(-along*14.0) - .62*along) * smoothstep(-.035,.29,r);
    float wave = (crossJet + .055*curl*smoothstep(.0,.32,r)) / max(.008,width);
    float nose = max(front-r,0.0) / max(width,.015);
    float d = length(float2(wave, nose));
    float tail = (1.0 - smoothstep(.64,1.0,along)) * (1.0-smoothstep(.68,1.04,p));
    float filaments = .5 + .5*sin(wave*16.0 + 12.0*eddy.y + 4.0*drift.x + 2.0*grain);
    float layer = .5 + .5*sin(wave*4.1 + 2.7*curl + 1.6*eddy.y);
    float density = (1.0 - smoothstep(.28,1.24,d)) * (.84 + .16*filaments);
    float diffusion = (1.0-smoothstep(.45,2.28,d + .36*drift.x))*(.28 + .36*layer + .25*filaments);
    float alpha = clamp(density + diffusion,0.0,1.0) * tail * smoothstep(-.035,.055,p);
    alpha *= smoothstep(.0,.105,r) * (1.0 - smoothstep(.44,.69,abs(axis.y)/max(r,.001)));
    float3 tint = k < .5 ? float3(.32,.68,1.) : k < 1.5 ? float3(.81,.52,1.) :
        k < 2.5 ? float3(.24,1.,.87) : float3(.56,.52,1.);
    float sheen = pow(max(.0,1.0-abs(d-.68)),5.0);
    float3 dye = mix(float3(.026,.016,.105), tint, .15 + .66*layer + .16*filaments);
    dye += tint * (.24*filaments + .23*sheen) + float3(.47,.8,.86)*sheen*layer*layer;
    return half4(clamp(dye,0.0,1.0)*alpha, alpha);
}
"""
