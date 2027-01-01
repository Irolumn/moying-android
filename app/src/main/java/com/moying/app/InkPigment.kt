package com.moying.app

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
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

/**
 * Single-pass GPU renderer for the face-on dive tunnel (`t >= 0.749f`).
 * Replaces 15+ giant off-screen curved paths and wide CPU strokes with one exact
 * analytical ray-aperture intersection pass written via BlendMode.SRC (no prior CLEAR needed).
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class InkTunnel {
    private val shader = RuntimeShader(TUNNEL_SHADER)
    private val paint = Paint().apply {
        shader = this@InkTunnel.shader
        blendMode = BlendMode.SRC
    }

    fun warmUp(canvas: Canvas) {
        shader.setFloatUniform("span", 64f)
        shader.setFloatUniform("unit", 100f)
        shader.setFloatUniform("rim", 11.8f)
        shader.setFloatUniform("far", 120f)
        shader.setFloatUniform("dive", 0.5f)
        shader.setFloatUniform("reveal", 1f)
        shader.setFloatUniform("drawSky", 0f)
        shader.setFloatUniform("drawFront", 0f)
        canvas.drawRect(0f, 0f, 1f, 1f, paint)
    }

    fun draw(
        canvas: Canvas,
        w: Float,
        h: Float,
        span: Float,
        unit: Float,
        rim: Float,
        far: Float,
        dive: Float,
        reveal: Float,
        drawSky: Boolean,
        drawFront: Boolean,
    ) {
        shader.setFloatUniform("span", span)
        shader.setFloatUniform("unit", unit)
        shader.setFloatUniform("rim", rim)
        shader.setFloatUniform("far", far)
        shader.setFloatUniform("dive", dive)
        shader.setFloatUniform("reveal", reveal)
        shader.setFloatUniform("drawSky", if (drawSky) 1f else 0f)
        shader.setFloatUniform("drawFront", if (drawFront) 1f else 0f)
        canvas.drawRect(-w * .5f, -h * .5f, w * .5f, h * .5f, paint)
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

private const val TUNNEL_SHADER = """
uniform float span;
uniform float unit;
uniform float rim;
uniform float far;
uniform float dive;
uniform float reveal;
uniform float drawSky;
uniform float drawFront;

float cross2(float2 a, float2 b) {
    return a.x * b.y - a.y * b.x;
}

float4 over(float4 dst, float3 rgb, float a) {
    float sa = clamp(a, 0.0, 1.0);
    return float4(rgb * sa + dst.rgb * (1.0 - sa), sa + dst.a * (1.0 - sa));
}

float gradT(float2 p, float2 p0, float2 p1) {
    float2 d = p1 - p0;
    return clamp(dot(p - p0, d) / max(dot(d, d), 1e-5), 0.0, 1.0);
}

float2 raySeg(float2 d, float2 a, float2 b) {
    float2 e = b - a;
    float denom = cross2(d, e);
    if (abs(denom) < 1e-6) return float2(-1.0, 1.0);
    float u = -cross2(d, a) / denom;
    if (u < -1e-4 || u > 1.0001) return float2(-1.0, 1.0);
    float2 p = a + clamp(u, 0.0, 1.0) * e;
    float t = dot(p, d);
    if (t <= 0.0) return float2(-1.0, 1.0);
    float2 n = normalize(float2(e.y, -e.x));
    if (dot(n, p) < 0.0) n = -n;
    return float2(t, max(dot(n, d), 0.25));
}

float2 rayQuad(float2 d, float2 a, float2 b, float2 c) {
    float2 p1 = 2.0 * (b - a);
    float2 p2 = a - 2.0 * b + c;
    float k0 = cross2(d, a);
    float k1 = cross2(d, p1);
    float k2 = cross2(d, p2);
    float u0 = -1.0;
    float u1 = -1.0;
    if (abs(k2) < 1e-5) {
        if (abs(k1) > 1e-5) u0 = -k0 / k1;
    } else {
        float disc = k1 * k1 - 4.0 * k2 * k0;
        if (disc >= 0.0) {
            float s = sqrt(disc);
            float inv = 0.5 / k2;
            u0 = (-k1 - s) * inv;
            u1 = (-k1 + s) * inv;
        }
    }
    float2 best = float2(-1.0, 1.0);
    for (int j = 0; j < 2; j++) {
        float u = (j == 0) ? u0 : u1;
        if (u >= -1e-3 && u <= 1.001) {
            float uc = clamp(u, 0.0, 1.0);
            float2 p = a + uc * (p1 + uc * p2);
            float t = dot(p, d);
            if (t > 0.0) {
                float2 tanv = p1 + 2.0 * uc * p2;
                float lenT = max(length(tanv), 1e-4);
                float2 n = float2(tanv.y, -tanv.x) / lenT;
                if (dot(n, p) < 0.0) n = -n;
                best = float2(t, max(dot(n, d), 0.25));
            }
        }
    }
    return best;
}

float2 evalAperture(float2 d) {
    float2 hit = raySeg(d, float2(-3.4, -9.4), float2(12.6, -1.4));
    if (hit.x > 0.0) return hit;
    hit = raySeg(d, float2(12.6, 1.6), float2(-4.4, 9.6));
    if (hit.x > 0.0) return hit;
    hit = raySeg(d, float2(-7.4, 8.6), float2(-5.4, -8.4));
    if (hit.x > 0.0) return hit;
    hit = rayQuad(d, float2(-5.4, -8.4), float2(-5.4, -10.4), float2(-3.4, -9.4));
    if (hit.x > 0.0) return hit;
    hit = rayQuad(d, float2(12.6, -1.4), float2(14.6, -0.4), float2(12.6, 1.6));
    if (hit.x > 0.0) return hit;
    hit = rayQuad(d, float2(-4.4, 9.6), float2(-7.4, 11.6), float2(-7.4, 8.6));
    if (hit.x > 0.0) return hit;
    return float2(6.344, 1.0);
}

float3 skyGrad(float r) {
    float t = clamp(r / max(span * 1.08, 1.0), 0.0, 1.0);
    float3 c0 = float3(0.2824, 0.2275, 0.5647);
    float3 c1 = float3(0.1294, 0.1059, 0.3059);
    float3 c2 = float3(0.0471, 0.0392, 0.1255);
    return (t < 0.56) ? mix(c0, c1, t / 0.56) : mix(c1, c2, (t - 0.56) / 0.44);
}

float3 wallGrad(float2 pos) {
    float t = gradT(pos, float2(0.0, -0.42 * span), float2(0.15 * span, 0.45 * span));
    float3 c0 = float3(0.3412, 0.2039, 0.6118);
    float3 c1 = float3(0.1451, 0.1255, 0.3216);
    float3 c2 = float3(0.0392, 0.0706, 0.1922);
    float3 c3 = float3(0.1059, 0.3255, 0.5137);
    float3 c4 = float3(0.3765, 0.8353, 0.8471);
    if (t < 0.25) return mix(c0, c1, t * 4.0);
    if (t < 0.50) return mix(c1, c2, (t - 0.25) * 4.0);
    if (t < 0.75) return mix(c2, c3, (t - 0.50) * 4.0);
    return mix(c3, c4, (t - 0.75) * 4.0);
}

float3 bevelGrad(float2 lp) {
    float t = gradT(lp, float2(50.0, 37.0), float2(55.0, 75.0));
    float3 c0 = float3(0.7765, 0.7176, 1.0000);
    float3 c1 = float3(0.3451, 0.2941, 0.7294);
    float3 c2 = float3(0.1882, 0.4039, 0.6706);
    float3 c3 = float3(0.1843, 0.7255, 0.7255);
    if (t < 0.3333) return mix(c0, c1, t * 3.0);
    if (t < 0.6667) return mix(c1, c2, (t - 0.3333) * 3.0);
    return mix(c2, c3, (t - 0.6667) * 3.0);
}

float3 enamelGrad(float2 lp) {
    float t = gradT(lp, float2(32.0, 36.0), float2(76.0, 75.0));
    float3 c0 = float3(0.9451, 0.8627, 1.0000);
    float3 c1 = float3(0.7804, 0.6745, 1.0000);
    float3 c2 = float3(0.6157, 0.8784, 1.0000);
    float3 c3 = float3(0.4706, 0.9647, 0.8118);
    float3 c4 = float3(0.7882, 1.0000, 0.9490);
    if (t < 0.21) return mix(c0, c1, t / 0.21);
    if (t < 0.53) return mix(c1, c2, (t - 0.21) / 0.32);
    if (t < 0.86) return mix(c2, c3, (t - 0.53) / 0.33);
    return mix(c3, c4, (t - 0.86) / 0.14);
}

float3 edgeLightGrad(float2 lp) {
    float t = gradT(lp, float2(41.0, 37.0), float2(64.0, 75.0));
    float3 c0 = float3(0.9725, 0.9608, 1.0000);
    float3 c1 = float3(0.7451, 0.6588, 0.9804);
    float3 c2 = float3(0.8941, 1.0000, 1.0000);
    float3 c3 = float3(0.2980, 0.6706, 0.7412);
    if (t < 0.3333) return mix(c0, c1, t * 3.0);
    if (t < 0.6667) return mix(c1, c2, (t - 0.3333) * 3.0);
    return mix(c2, c3, (t - 0.6667) * 3.0);
}

float3 innerLipGrad(float2 lp) {
    float t = gradT(lp, float2(44.0, 50.0), float2(57.0, 68.0));
    float3 c0 = float3(0.3255, 0.2196, 0.5255);
    float3 c1 = float3(0.2392, 0.4863, 0.7922);
    float3 c2 = float3(0.8000, 1.0000, 1.0000);
    return (t < 0.5) ? mix(c0, c1, t * 2.0) : mix(c1, c2, (t - 0.5) * 2.0);
}

half4 main(float2 pos) {
    float r = length(pos);
    float scaleFar = unit * 115.0 / (115.0 + far);
    float scaleRim = unit * 115.0 / (115.0 + rim);
    float revAlpha = clamp(1.0 - reveal, 0.0, 1.0);
    float4 holeCol = float4(float3(0.0471, 0.0392, 0.1255) * revAlpha, revAlpha);
    // Outside these conservative radii no ray can hit the bevel or a luminous
    // ring. Keep the exact quadratic intersection only where it affects a pixel.
    if (r < 5.5 * scaleFar - span * 0.035 - 2.0) return half4(holeCol);
    if (drawFront > 0.5 && r > unit * 15.5 + 2.0)
        return half4(enamelGrad(pos / unit + float2(51.4, 59.4)), 1.0);
    if (drawFront < 0.5 && drawSky > 0.5 && r > scaleRim * 15.0 + 3.0)
        return half4(skyGrad(r), 1.0);
    float2 dir = (r > 1e-4) ? (pos / r) : float2(1.0, 0.0);
    float2 apt = evalAperture(dir);
    float R = apt.x;
    float ca = apt.y;

    float dFar = (r - R * scaleFar) * ca;
    float dRim = (r - R * scaleRim) * ca;

    float passageDepth = far - rim;
    if (passageDepth < 0.01) {
        if (drawSky < 0.5) return half4(holeCol);
        float4 skyCol = float4(skyGrad(r), 1.0);
        return half4(mix(holeCol, skyCol, smoothstep(-0.75, 0.75, dFar)));
    }
    if (dFar < -span * 0.035 && drawFront < 0.5) {
        return half4(holeCol);
    }

    float holeOutCov = smoothstep(-0.75, 0.75, dFar);
    float4 outCol = holeCol;
    if (holeOutCov > 0.0) {
        float3 baseRgb = wallGrad(pos);
        if (drawSky > 0.5 && drawFront < 0.5 && dRim > -1.0) {
            baseRgb = mix(baseRgb, skyGrad(r), smoothstep(-0.75, 0.75, dRim));
        }
        outCol = mix(holeCol, float4(baseRgb, 1.0), holeOutCov);
    }

    float strength = smoothstep(0.34, 0.65, dive);
    if (strength > 0.002 && dFar > -span * 0.035) {
        float phase = fract(dive * dive * 3.7);
        float ringMask = (drawSky > 0.5 && drawFront < 0.5) ? (1.0 - smoothstep(-2.0, 2.0, dRim)) : 1.0;
        if (ringMask > 0.001) {
            for (int i = 0; i < 6; i++) {
                float f = (float(i) + 1.0 - phase) / 6.0;
                float inten = strength * sin(3.14159265 * f);
                if (inten > 0.005) {
                    float z = rim + passageDepth * f;
                    float sRing = unit * 115.0 / (115.0 + z);
                    float dRing = abs(r - R * sRing) * ca;
                    float th = clamp(sRing * 0.043, 0.75, span * 0.006);
                    float glowHalf = th * 2.5;
                    if (dRing < glowHalf + 1.0) {
                        float3 tint = (f < 0.53) ? float3(0.6078, 0.9176, 1.0000) : float3(0.6863, 0.6196, 1.0000);
                        float aGlow = 0.12 * inten * ringMask * (1.0 - smoothstep(glowHalf - 0.75, glowHalf + 0.75, dRing));
                        float aCore = 0.85 * inten * ringMask * (1.0 - smoothstep(th * 0.5 - 0.75, th * 0.5 + 0.75, dRing));
                        outCol = over(outCol, tint, aGlow);
                        outCol = over(outCol, tint, aCore);
                    }
                }
            }
        }
        float holeRimHalf = span * 0.0014;
        if (abs(dFar) < holeRimHalf + 1.0) {
            float aHole = 0.78 * strength * (1.0 - smoothstep(holeRimHalf - 0.75, holeRimHalf + 0.75, abs(dFar)));
            outCol = over(outCol, float3(0.6902, 1.0000, 1.0000), aHole);
        }
    }

    if (drawFront > 0.5) {
        float bevelBand = 0.12 * scaleRim;
        if (dRim > -bevelBand - 1.5) {
            float2 logoRim = pos / scaleRim + float2(51.4, 59.4);
            float bevCov = smoothstep(-0.75, 0.75, dRim);
            if (bevCov > 0.0) outCol = over(outCol, bevelGrad(logoRim), bevCov);
            if (abs(dRim) < bevelBand + 1.0) {
                float aRim = 0.85 * (1.0 - smoothstep(bevelBand - 0.75, bevelBand + 0.75, abs(dRim)));
                outCol = over(outCol, float3(0.7137, 1.0000, 1.0000), aRim);
            }
        }
        float dFront = (r - R * unit) * ca;
        float edgeHalf = 0.525 * unit;
        if (dFront > -edgeHalf - 1.5) {
            float2 logo0 = pos / unit + float2(51.4, 59.4);
            float frontCov = smoothstep(-0.75, 0.75, dFront);
            if (frontCov > 0.0) outCol = over(outCol, enamelGrad(logo0), frontCov);
            float absFront = abs(dFront);
            if (absFront < edgeHalf + 1.0) {
                float aEdge = 1.0 - smoothstep(edgeHalf - 0.75, edgeHalf + 0.75, absFront);
                outCol = over(outCol, edgeLightGrad(logo0), aEdge);
                float lipHalf = 0.445 * unit;
                if (absFront < lipHalf + 1.0) {
                    float aLip = 1.0 - smoothstep(lipHalf - 0.75, lipHalf + 0.75, absFront);
                    outCol = over(outCol, innerLipGrad(logo0), aLip);
                    float whiteHalf = 0.105 * unit;
                    if (absFront < whiteHalf + 1.0) {
                        float aWhite = 0.88 * (1.0 - smoothstep(whiteHalf - 0.75, whiteHalf + 0.75, absFront));
                        outCol = over(outCol, float3(1.0, 1.0, 1.0), aWhite);
                    }
                }
            }
        }
    }

    return half4(clamp(outCol, 0.0, 1.0));
}
"""
