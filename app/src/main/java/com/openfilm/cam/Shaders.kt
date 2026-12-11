package com.openfilm.cam

/** GLSL ES 1.00 source (runs on an ES 3.0 context, links everywhere). */
object Shaders {

    const val QUAD_VS = """
precision highp float;
attribute vec2 aPos;
varying vec2 vTex;
void main() {
    vTex = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    const val OES_FS = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vTex;
uniform samplerExternalOES uExt;
uniform mat4 uST;
uniform mat3 uRot;
uniform vec2 uCover;
uniform sampler2D uLut;
uniform float uUseLut;
uniform float uLutIntensity;
uniform float uExposure;
uniform float uContrast;
uniform float uSaturation;
uniform float uWarmth;
uniform float uFade;
uniform int uFilterMode;
uniform float uFilterStrength;

vec3 atlas(vec3 c) {
    float b = clamp(c.b, 0.0, 0.9999) * 64.0;
    float tile = floor(b);
    vec2 origin = vec2(mod(tile, 8.0), floor(tile / 8.0)) * 64.0;
    vec2 pq = clamp(c.rg, 0.0, 1.0) * 63.0;
    return texture2D(uLut, (origin + 0.5 + pq) / 512.0).rgb;
}

void main() {
    vec3 p = uRot * vec3(vTex, 1.0);
    vec2 q = (p.xy - 0.5) * uCover + 0.5;
    vec2 uv = (uST * vec4(q, 0.0, 1.0)).xy;

    vec3 c = texture2D(uExt, uv).rgb;

    c *= exp2(uExposure);
    c = (c - 0.5) * uContrast + 0.5;
    float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
    c = mix(vec3(l), c, uSaturation);
    c.r += uWarmth * 0.045;
    c.b -= uWarmth * 0.045;
    c = mix(c, c * 0.86 + 0.10, uFade);

    if (uUseLut > 0.5) {
        c = mix(c, atlas(clamp(c, 0.0, 1.0)), uLutIntensity);
    }

    // OpenFilm-authored creative filter layer, applied after the camera LUT.
    vec3 styled = c;
    float lum = dot(c, vec3(0.2126, 0.7152, 0.0722));
    if (uFilterMode == 1) {
        styled = c * vec3(1.08, 1.02, 0.91) + vec3(0.015, 0.005, -0.012);
    } else if (uFilterMode == 2) {
        styled = c * vec3(0.92, 1.00, 1.09) + vec3(-0.008, 0.005, 0.018);
    } else if (uFilterMode == 3) {
        styled = vec3(lum);
    } else if (uFilterMode == 4) {
        styled = c * 0.84 + vec3(0.12);
    } else if (uFilterMode == 5) {
        vec3 punch = (c - 0.5) * 1.12 + 0.5;
        float punchLum = dot(punch, vec3(0.2126, 0.7152, 0.0722));
        styled = mix(vec3(punchLum), punch, 1.20);
    } else if (uFilterMode == 6) {
        styled = vec3(
            dot(c, vec3(0.393, 0.769, 0.189)),
            dot(c, vec3(0.349, 0.686, 0.168)),
            dot(c, vec3(0.272, 0.534, 0.131))
        );
    } else if (uFilterMode == 7) {
        styled = c * vec3(1.02, 1.00, 1.04) + vec3(0.025, 0.018, 0.035);
    } else if (uFilterMode == 8) {
        styled = c * vec3(1.04, 0.99, 1.06);
        styled.r = mix(styled.r, c.g, 0.035);
        styled.b = mix(styled.b, c.r, 0.045);
    } else if (uFilterMode == 9) {
        vec3 bleach = (c - 0.5) * 1.18 + 0.5;
        float bleachLum = dot(bleach, vec3(0.2126, 0.7152, 0.0722));
        styled = mix(vec3(bleachLum), bleach, 0.56);
    }
    c = mix(c, clamp(styled, 0.0, 1.0), clamp(uFilterStrength, 0.0, 1.0));

    gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""

    const val BRIGHT_FS = """
precision mediump float;
varying vec2 vTex;
uniform sampler2D uImage;
uniform float uThreshold;
uniform vec3 uTint;
void main() {
    vec3 c = texture2D(uImage, vTex).rgb;
    float l = max(c.r, max(c.g, c.b));
    float m = clamp((l - uThreshold) / max(1.0 - uThreshold, 0.001), 0.0, 1.0);
    gl_FragColor = vec4(c * m * uTint, 1.0);
}
"""

    const val BLUR_FS = """
precision mediump float;
varying vec2 vTex;
uniform sampler2D uImage;
uniform vec2 uDir;
void main() {
    vec3 s = texture2D(uImage, vTex).rgb * 0.2270270270;
    s += (texture2D(uImage, vTex + uDir * 1.3846153846).rgb
        + texture2D(uImage, vTex - uDir * 1.3846153846).rgb) * 0.3162162162;
    s += (texture2D(uImage, vTex + uDir * 3.2307692308).rgb
        + texture2D(uImage, vTex - uDir * 3.2307692308).rgb) * 0.0702702703;
    gl_FragColor = vec4(s, 1.0);
}
"""

    const val COMPOSITE_FS = """
precision mediump float;
varying vec2 vTex;
uniform sampler2D uSharp;
uniform sampler2D uHalo;
uniform vec2 uTexel;
uniform float uHalation;
uniform float uGrain;
uniform float uGrainSize;
uniform float uVigAmount;
uniform float uVigInner;
uniform float uVigOuter;
uniform float uDispersion;
uniform float uSoftness;
uniform float uTime;
uniform float uAspect;

float hash(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);
}

void main() {
    vec2 d = vTex - 0.5;
    float spread = uDispersion * 2.0;

    vec3 c;
    c.r = texture2D(uSharp, vTex + d * spread * 0.004).r;
    c.g = texture2D(uSharp, vTex).g;
    c.b = texture2D(uSharp, vTex - d * spread * 0.004).b;

    c += texture2D(uHalo, vTex).rgb * uHalation;

    if (uSoftness > 0.0) {
        vec3 s = texture2D(uSharp, vTex + vec2(uTexel.x, 0.0)).rgb
               + texture2D(uSharp, vTex - vec2(uTexel.x, 0.0)).rgb
               + texture2D(uSharp, vTex + vec2(0.0, uTexel.y)).rgb
               + texture2D(uSharp, vTex - vec2(0.0, uTexel.y)).rgb;
        c = mix(c, s * 0.25, uSoftness);
    }

    float g = hash(floor(vTex * 512.0 / max(uGrainSize, 0.25)) + uTime);
    c += (g - 0.5) * uGrain * 0.30;

    float r = length(d * vec2(uAspect, 1.0));
    c *= 1.0 - smoothstep(uVigInner, uVigOuter, r) * uVigAmount;

    gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""
}
