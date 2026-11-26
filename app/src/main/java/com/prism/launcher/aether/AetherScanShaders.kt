package com.prism.launcher.aether

/**
 * GLSL for Aether's scanned body, her clothes and her hair.
 *
 * ## ONE IDLE FOR EVERYTHING
 *
 * The scan has no skeleton, so she is animated by a function of rest position rather than by bones:
 * [ANIMATE] is included in all three vertex shaders, which is why a skirt, a sleeve and a ponytail move
 * exactly with the body under them -- they are bent by the same function at the same instant. Its
 * timing is the old rigged idle's, number for number: a 12-second loop, one sway cycle with the chest
 * and head answering late, three breaths, a slow fore-aft drift, head yaw/pitch/tilt on their own
 * phases, and the arrival -- head lowered, then raised to camera -- fading out over 2.5 seconds.
 *
 * ## THE BLINK
 *
 * She has no eyelids in the scan, so the lid is drawn: inside each eye's opening, a lid the colour of
 * the skin above the eye comes down from the top edge, with a lash line along its edge. The timing is
 * the old rig's blink curve (fast down, a beat closed, a slower lift) at the same loop frames.
 */
object AetherScanShaders {

    /** Slots FOUNDATION..FACE_GLITTER, in Slot order. The fragment shader indexes by these. */
    const val MAKEUP_SLOTS = com.prism.launcher.aether.look.ScanDraw.MAKEUP_SLOTS

    val ANIMATE = """
        uniform float uTime;
        // Phase 12: her breathing (its phase, integrated from her breathing rate, and its depth) and her slump.
        uniform float uBreathPhase;
        uniform float uBreathAmp;
        uniform float uSlump;
        uniform vec3 uNeck;
        uniform vec3 uChest;
        uniform vec3 uPelvis;
        uniform float uGroundY;
        uniform vec3 uShoulderL;
        uniform vec3 uShoulderR;
        const float TAU = 6.2831853;
        const float DEG = 0.0174533;
        float wv(float ph, float cycles, float off, float lag) { return sin(TAU * (cycles * (ph - lag) + off)); }
        mat3 rotY(float a) { float c = cos(a), s = sin(a); return mat3(c, 0.0, -s, 0.0, 1.0, 0.0, s, 0.0, c); }
        mat3 rotX(float a) { float c = cos(a), s = sin(a); return mat3(1.0, 0.0, 0.0, 0.0, c, s, 0.0, -s, c); }
        mat3 rotZ(float a) { float c = cos(a), s = sin(a); return mat3(c, s, 0.0, -s, c, 0.0, 0.0, 0.0, 1.0); }
        uniform vec3 uElbowL;
        uniform vec3 uElbowR;
        uniform vec3 uWristL;
        uniform vec3 uWristR;
        // Her own pose (Phase 9: what her motor system did), blended over the idle: uPoseOn 0 leaves the idle alone.
        uniform float uPoseOn;
        uniform vec2 uHeadPose;     // neck yaw (+ to her right), pitch (+ down), degrees from rest
        uniform vec2 uArmPoseL;     // shoulder flexion, elbow flexion, degrees from rest
        uniform vec2 uArmPoseR;
        uniform vec2 uElbowT;       // where each elbow sits along its arm (0 shoulder .. 1 fingertip)
        uniform vec3 uMouth;
        uniform vec3 uChin;
        uniform vec3 uEyePosL;
        uniform vec3 uEyePosR;
        uniform vec2 uBrowPose;     // brow raise, left and right (0..1)
        uniform vec2 uSmilePose;    // lip corners pulled, left and right
        uniform float uJawPose;     // the jaw open
        uniform float uRoundPose;   // the lips rounded
        // Phase 18: her legs as her spinal cord drives them (hip flexion, knee flexion, ankle dorsiflexion; degrees from
        // the scanned stance), the arms' swing against them, and how much she is stepping (0 standing .. 1 striding).
        uniform vec3 uHipL;
        uniform vec3 uKneeL;
        uniform vec3 uAnkleL;
        uniform vec3 uHipR;
        uniform vec3 uKneeR;
        uniform vec3 uAnkleR;
        uniform vec3 uLegL;
        uniform vec3 uLegR;
        uniform vec2 uGaitArms;
        uniform float uGaitOn;
        // Which leg a vertex went with (0 right, 1 left) and whether it lies below the crotch (1): the body passes
        // them on, and drops the scan's faces that bridge the inner thighs while she walks.
        vec2 gLeg = vec2(0.5, 0.0);
        // One leg, distal joint first (each rotation then carries the joints below it), blended in by [w] (its side).
        void legChain(inout vec3 p, inout vec3 n, inout vec3 t, vec3 hip, vec3 knee, vec3 ankle, vec3 a, float w) {
            if (w <= 0.0) return;
            vec3 q = p; vec3 m = n; vec3 u = t;
            float wa = smoothstep(ankle.y + 0.03, ankle.y - 0.02, p.y);
            mat3 ra = rotX(-a.z * DEG * wa); q = ankle + ra * (q - ankle); m = ra * m; u = ra * u;
            float wk = smoothstep(knee.y + 0.05, knee.y - 0.05, p.y);
            mat3 rk = rotX(a.y * DEG * wk); q = knee + rk * (q - knee); m = rk * m; u = rk * u;
            float wh = smoothstep(hip.y + 0.04, hip.y - 0.12, p.y);
            mat3 rh = rotX(-a.x * DEG * wh); q = hip + rh * (q - hip); m = rh * m; u = rh * u;
            p = mix(p, q, w); n = normalize(mix(n, m, w)); t = mix(t, u, w);
        }
        float segDist(vec3 p, vec3 a, vec3 b) {
            vec3 ab = b - a;
            return length(p - (a + ab * clamp(dot(p - a, ab) / max(dot(ab, ab), 1e-6), 0.0, 1.0)));
        }
        // [tag]: +-10 marks a copy of an inner-thigh vertex made for one leg (ScanDraw.bodyMesh): it goes with that leg.
        void legs(inout vec3 p, inout vec3 n, inout vec3 t, float tag) {
            if (uGaitOn <= 0.0) return;
            // Which leg: the nearer bone (thigh, shin) -- not the side of the midline, which splits the inner thighs
            // where they touch and stretches sheets between the legs as they part. Above the hips both blend.
            float dl = min(segDist(p, uHipL, uKneeL), segDist(p, uKneeL, uAnkleL));
            float dr = min(segDist(p, uHipR, uKneeR), segDist(p, uKneeR, uAnkleR));
            float bySide = smoothstep(-0.015, 0.015, (p.x - uPelvis.x) * sign(uHipL.x - uPelvis.x));
            float byBone = abs(tag) >= 9.0 ? step(0.0, tag) : step(dl, dr);
            float wl = mix(byBone, bySide, smoothstep(min(uHipL.y, uHipR.y) - 0.06, min(uHipL.y, uHipR.y) + 0.02, p.y));
            gLeg = vec2(byBone, step(p.y, min(uHipL.y, uHipR.y) - 0.07));
            vec3 pr = p; vec3 nr = n; vec3 tr = t;
            legChain(p, n, t, uHipL, uKneeL, uAnkleL, uLegL, wl);
            // The right leg from the rest position too (each vertex belongs to one side, or blends across the seam).
            if (wl < 1.0) {
                legChain(pr, nr, tr, uHipR, uKneeR, uAnkleR, uLegR, 1.0);
                p = mix(pr, p, wl); n = normalize(mix(nr, n, wl)); t = mix(tr, t, wl);
            }
        }
        // The arm swing at full weight (the step 0 below), for colliding things against the arms.
        mat3 armSwing(float outward) {
            float ph = mod(uTime, 12.0) / 12.0;
            float swing = (wv(ph, 1.0, 0.0, 0.085) * 2.2 + wv(ph, 3.0, 0.15, 0.05) * 0.6) * DEG;
            float spread = (2.0 + 1.2 * wv(ph, 2.0, 0.37, 0.06)) * DEG * outward;
            return rotZ(spread) * rotX(-swing);
        }
        vec3 closestOn(vec3 p, vec3 a, vec3 b) {
            vec3 ab = b - a;
            return a + ab * clamp(dot(p - a, ab) / max(dot(ab, ab), 1e-6), 0.0, 1.0);
        }
        // Keeps a rest-space point [p] out of one arm segment as the arm swings: only the overlap the
        // MOTION causes is resolved -- everything was already collided against the arm at rest.
        void pushFromSegment(inout vec3 p, vec3 a, vec3 b, vec3 pivot, mat3 r, float radius) {
            float restPen = radius - length(p - closestOn(p, a, b));
            vec3 a2 = pivot + r * (a - pivot);
            vec3 b2 = pivot + r * (b - pivot);
            vec3 c = closestOn(p, a2, b2);
            vec3 away = p - c;
            float d = length(away);
            float extra = (radius - d) - max(restPen, 0.0);
            if (extra > 0.0 && d > 1e-5) p += away / d * extra;
        }
        void collideArms(inout vec3 p) {
            mat3 rl = armSwing(sign(uShoulderL.x - uChest.x));
            mat3 rr = armSwing(sign(uShoulderR.x - uChest.x));
            pushFromSegment(p, uShoulderL, uElbowL, uShoulderL, rl, 0.05);
            pushFromSegment(p, uElbowL, uWristL, uShoulderL, rl, 0.04);
            pushFromSegment(p, uShoulderR, uElbowR, uShoulderR, rr, 0.05);
            pushFromSegment(p, uElbowR, uWristR, uShoulderR, rr, 0.04);
        }
        // Her motor system's pose, in rest space, before the idle moves anything: the face's action units, then each
        // arm's elbow and shoulder.
        void ownPose(inout vec3 p, inout vec3 n, inout vec3 t, float arm) {
            if (uPoseOn < 0.5) return;
            bool leftSide = (p.x - uMouth.x) * (uEyePosL.x - uMouth.x) > 0.0;
            float m = length((p - uMouth) * vec3(1.0, 1.0, 0.6));
            float jaw = smoothstep(uMouth.y + 0.002, uMouth.y - 0.01, p.y) * (1.0 - smoothstep(0.035, 0.065, m)) * step(uChin.y - 0.025, p.y);
            p.y -= uJawPose * 0.010 * jaw;
            float corner = (1.0 - smoothstep(0.012, 0.03, length(p - uMouth))) * smoothstep(0.004, 0.016, abs(p.x - uMouth.x));
            float smile = leftSide ? uSmilePose.x : uSmilePose.y;
            p.y += smile * 0.003 * corner;
            p.x += sign(p.x - uMouth.x) * (smile * 0.0015 - uRoundPose * 0.002) * corner;
            p.z += uRoundPose * 0.002 * (1.0 - smoothstep(0.008, 0.02, length(p - uMouth)));
            vec3 ey = leftSide ? uEyePosL : uEyePosR;
            float brow = (1.0 - smoothstep(0.015, 0.035, length((p - ey).xz))) * smoothstep(ey.y + 0.006, ey.y + 0.015, p.y)
                       * (1.0 - smoothstep(ey.y + 0.03, ey.y + 0.045, p.y));
            p.y += (leftSide ? uBrowPose.x : uBrowPose.y) * 0.004 * brow;
            if (arm != 0.0 && abs(arm) < 9.0) {
                float along = abs(arm) - 1.0;
                bool left = arm > 0.0;
                vec2 a = left ? uArmPoseL : uArmPoseR;
                float et = left ? uElbowT.x : uElbowT.y;
                vec3 el = left ? uElbowL : uElbowR;
                vec3 sh = left ? uShoulderL : uShoulderR;
                float we = smoothstep(et - 0.04, et + 0.04, along);
                mat3 re = rotX(-a.y * DEG * we);
                p = el + re * (p - el); n = re * n; t = re * t;
                mat3 rs = rotX(-a.x * DEG * smoothstep(0.03, 0.25, along));
                p = sh + rs * (p - sh); n = rs * n; t = rs * t;
            }
        }
        void animate(inout vec3 p, inout vec3 n, inout vec3 t, float arm) {
            if (arm == 0.0 || abs(arm) >= 9.0) legs(p, n, t, arm);
            ownPose(p, n, t, arm);
            float ph = mod(uTime, 12.0) / 12.0;
            // 0. The arms, first, because they hang from the shoulders and everything after this carries
            // them along. They swing a little forward and back, LATE behind the sway (the old rig's
            // hands lagged the torso the same way), lift slightly with each breath, and float a
            // couple of degrees out from her sides -- now that they are free of her thighs.
            if (arm != 0.0 && abs(arm) < 9.0) {
                float along = abs(arm) - 1.0;
                vec3 pivot = arm > 0.0 ? uShoulderL : uShoulderR;
                float outward = sign(pivot.x - uChest.x);
                float w = smoothstep(0.03, 0.25, along);
                float swing = ((wv(ph, 1.0, 0.0, 0.085) * 2.2 + wv(ph, 3.0, 0.15, 0.05) * 0.6) * (1.0 - uGaitOn)
                             + (arm > 0.0 ? uGaitArms.x : uGaitArms.y)) * DEG * w;
                float spread = (2.0 + 1.2 * wv(ph, 2.0, 0.37, 0.06)) * DEG * w * outward;
                mat3 r = rotZ(spread) * rotX(-swing);
                p = pivot + r * (p - pivot); n = r * n; t = r * t;
            }
            float sway = wv(ph, 1.0, 0.0, 0.0);
            float swayChest = wv(ph, 1.0, 0.0, 0.055);
            float swayHead = wv(ph, 1.0, 0.0, 0.10);
            float breath = sin(TAU * uBreathPhase) * uBreathAmp;
            float breathLate = sin(TAU * (uBreathPhase - 0.09)) * uBreathAmp;
            float drift = wv(ph, 2.0, 0.37, 0.0);
            float headYaw = wv(ph, 1.0, 0.28, 0.0);
            float headPitch = wv(ph, 2.0, 0.61, 0.0);
            float headTilt = wv(ph, 1.0, 0.72, 0.0);
            float intro = 1.0 - smoothstep(0.0, 2.5, uTime);

            // 1. The weight shift: feet planted, the lean growing up to the hips.
            float hipsW = smoothstep(uGroundY + 0.05, uPelvis.y, p.y);
            p += vec3(sway * 0.011 * (1.0 - uGaitOn), -abs(sway) * 0.004 * (1.0 - uGaitOn) + breath * 0.0012, drift * 0.005 * (1.0 - uGaitOn)) * hipsW;
            // 2. The chest answers the hips late and the other way, and rocks with the breath.
            float chestW = smoothstep(uPelvis.y, uChest.y + 0.05, p.y);
            mat3 chest = rotY(-swayChest * 0.9 * DEG * chestW) * rotX((breath * 1.15 + drift * 0.4 + uSlump * 6.0) * DEG * chestW);
            p = uPelvis + chest * (p - uPelvis); n = chest * n; t = chest * t;
            // 3. Breathing: the ribcage swells forward and the shoulders lift, just behind it.
            float rib = exp(-pow((p.y - uChest.y) / 0.12, 2.0)) * smoothstep(-0.04, 0.08, p.z - uChest.z);
            p.z += breath * 0.0035 * rib;
            float shoulders = smoothstep(uChest.y - 0.05, uNeck.y - 0.03, p.y) * (1.0 - smoothstep(uNeck.y, uNeck.y + 0.06, p.y));
            p.y += breathLate * 0.0022 * shoulders;
            // 4. The head, latest of all, plus its own drift and the arrival's raised chin.
            float headW = smoothstep(uNeck.y - 0.02, uNeck.y + 0.06, p.y);
            mat3 head = rotY((-swayHead * 0.7 + headYaw * 1.6 - uPoseOn * uHeadPose.x) * DEG * headW)
                      * rotX((headPitch * 1.1 + intro * 9.0 + uPoseOn * uHeadPose.y + uSlump * 5.0) * DEG * headW)
                      * rotZ(headTilt * 1.3 * DEG * headW);
            p = uNeck + head * (p - uNeck); n = head * n; t = head * t;
        }
    """.trimIndent()

    /**
     * Lighting shared by skin, cloth and hair: the room she stands in.
     *
     * The light is the room's, rendered in Blender (`art/blender/aether_room.py`): a sunlit plaster room with a
     * window on her right and a frosted arch behind her. The sun through the window is the KEY -- a directional light
     * with a shadow map, so her arms shadow her sides and her hair her neck -- and everything else (the sky through
     * the window, the bounce off the sunlit wall and floor) is image-based: [uEnv] holds the room's panorama
     * prefiltered for three specular roughnesses and for diffuse irradiance (RGBM, 4 levels stacked).
     *
     * Colours are lit in LINEAR light and then tone mapped (ACES, fitted), which is what makes a render read as a
     * photograph: textures are sRGB, so they are decoded first.
     */
    val LIGHT = """
        uniform sampler2D uEnv;
        uniform float uEnvGain;
        uniform float uKeyGain;
        uniform float uExposure;
        uniform highp sampler2DShadow uShadow;
        uniform mat4 uShadowMat;
        uniform float uShadowOn;
        uniform vec2 uShadowTexel;
        vec3 toLinear(vec3 c) { return pow(max(c, vec3(0.0)), vec3(2.2)); }
        vec3 toDisplay(vec3 c) {
            c *= uExposure;
            vec3 m = (c * (2.51 * c + 0.03)) / (c * (2.43 * c + 0.59) + 0.14);
            return pow(clamp(m, 0.0, 1.0), vec3(1.0 / 2.2));
        }
        // The sun through window glass: warm.
        const vec3 KEY_COLOUR = vec3(1.0, 0.90, 0.78);
        vec3 rgbm(vec4 t) { return pow(t.rgb, vec3(2.2)) * t.a * 8.0; }
        // The room in direction d (renderer axes): level 0..2 = specular roughness 0.25, 0.45, 0.7; 3 = irradiance.
        // The world turns with the camera's orbit; the sky (and its light) stays put: world directions back into the
        // sky's frame (her space, unturned).
        uniform mat3 uEnvRot;
        uniform float uEnvRotOn;
        vec3 envDir(vec3 d) { return uEnvRotOn > 0.5 ? uEnvRot * d : d; }
        vec3 envAt(vec3 d, float level) {
            d = normalize(envDir(d));
            float u = 0.5 + atan(d.x, -d.z) / 6.2831853;
            float v = clamp(0.5 - asin(clamp(d.y, -1.0, 1.0)) / 3.1415927, 0.5 / 64.0, 1.0 - 0.5 / 64.0);
            float l0 = floor(level);
            float l1 = min(l0 + 1.0, 3.0);
            vec3 a = rgbm(textureLod(uEnv, vec2(u, (v + l0) / 4.0), 0.0));
            vec3 b = rgbm(textureLod(uEnv, vec2(u, (v + l1) / 4.0), 0.0));
            return mix(a, b, level - l0) * uEnvGain;
        }
        vec3 envDiffuse(vec3 n) { return envAt(n, 3.0); }
        // A window's room light: off in about half the rooms at dusk; in the rest a lamp of its own colour temperature
        // (warm 2700 K, neutral 3500 K, office 4500 K) and brightness, strongest near the ceiling (y: height in the
        // storey, metres). [r] is the window's own random number.
        vec3 roomLight(float r, float y, float night) {
            float on = step(fract(r * 13.7), mix(0.12, 0.48, night));
            int t = int(fract(r * 5.31) * 2.999);
            vec3 c = t == 0 ? vec3(1.0, 0.72, 0.45) : (t == 1 ? vec3(1.0, 0.86, 0.68) : vec3(0.92, 0.95, 1.0));
            float level = mix(0.35, 1.0, fract(r * 31.9)) * (0.5 + 0.5 * smoothstep(0.4, 3.0, y));
            return c * on * level;
        }
        vec3 envSpecular(vec3 r, float rough) {
            float lv = rough < 0.45 ? (rough - 0.25) / 0.2 : 1.0 + (rough - 0.45) / 0.25;
            return envAt(r, clamp(lv, 0.0, 2.0));
        }
        // The sun's light reaching [world]: 9 taps of the shadow map, a soft penumbra (the sun is a disc, the window
        // glass diffuses), offset along the normal so the surface never shadows itself.
        // The city's buildings: a wide shadow map round her (CITY_SHADOW_VERTEX), four taps.
        uniform highp sampler2DShadow uCityShadow;
        uniform mat4 uCityShadowMat;
        uniform float uCityShadowOn;
        uniform vec2 uCityShadowTexel;
        float cityShadow(vec3 world, vec3 n) {
            if (uCityShadowOn < 0.5) return 1.0;
            vec4 s = uCityShadowMat * vec4(world + n * 0.08, 1.0);
            vec3 p = s.xyz / s.w;
            if (p.x < 0.0 || p.x > 1.0 || p.y < 0.0 || p.y > 1.0 || p.z > 1.0) return 1.0;
            float sum = 0.0;
            for (int i = 0; i < 4; i++) {
                vec2 o = vec2(float(i & 1), float(i >> 1)) - 0.5;
                sum += texture(uCityShadow, vec3(p.xy + o * uCityShadowTexel * 1.5, p.z - 0.0015));
            }
            return sum * 0.25;
        }
        float keyShadow(vec3 world, vec3 n) {
            float city = cityShadow(world, n);
            if (uShadowOn < 0.5) return city;
            vec4 s = uShadowMat * vec4(world + n * 0.006, 1.0);
            vec3 p = s.xyz / s.w;
            if (p.x < 0.0 || p.x > 1.0 || p.y < 0.0 || p.y > 1.0 || p.z > 1.0) return city;
            vec2 k[8] = vec2[8](vec2(-0.94, -0.40), vec2(0.95, -0.77), vec2(-0.09, -0.93), vec2(0.34, 0.29),
                                vec2(-0.92, 0.46), vec2(-0.49, -0.53), vec2(0.87, 0.21), vec2(-0.24, 0.97));
            float sum = texture(uShadow, vec3(p.xy, p.z - 0.0012));
            for (int i = 0; i < 8; i++) sum += texture(uShadow, vec3(p.xy + k[i] * uShadowTexel * 2.5, p.z - 0.0012));
            return min(sum / 9.0, city);
        }
        // GGX specular with Schlick fresnel.
        float ggx(vec3 n, vec3 l, vec3 v, float rough, float f0) {
            vec3 h = normalize(l + v);
            float nh = max(dot(n, h), 0.0), nl = max(dot(n, l), 0.0), nv = max(dot(n, v), 1e-3);
            float a = rough * rough; float a2 = a * a;
            float d = a2 / (3.14159 * pow(nh * nh * (a2 - 1.0) + 1.0, 2.0));
            float k = a * 0.5;
            float g = (nl / (nl * (1.0 - k) + k)) * (nv / (nv * (1.0 - k) + k));
            float f = f0 + (1.0 - f0) * pow(1.0 - max(dot(h, v), 0.0), 5.0);
            return d * g * f / max(4.0 * nl * nv, 1e-3) * nl;
        }
        // Fibres standing off a cloth's surface catch light at grazing angles: the Charlie sheen distribution
        // (Estevez and Kulla 2017) with Neubelt's visibility term.
        float charlie(vec3 n, vec3 l, vec3 v, float rough) {
            vec3 h = normalize(l + v);
            float nh = max(dot(n, h), 0.0);
            float inv = 1.0 / max(rough * rough, 0.02);
            float sin2 = max(1.0 - nh * nh, 0.0078125);
            float d = (2.0 + inv) * pow(sin2, inv * 0.5) / 6.2831853;
            float nl = max(dot(n, l), 0.0), nv = max(dot(n, v), 1e-3);
            return d / (4.0 * (nl + nv - nl * nv)) * nl;
        }
        // A frame from screen-space derivatives of position and a texture coordinate (Schueler 2006): tangent-space
        // normal maps without stored tangents.
        mat3 cotangentFrame(vec3 n, vec3 p, vec2 uv) {
            vec3 dp1 = dFdx(p), dp2 = dFdy(p);
            vec2 duv1 = dFdx(uv), duv2 = dFdy(uv);
            vec3 dp2p = cross(dp2, n), dp1p = cross(n, dp1);
            vec3 t = dp2p * duv1.x + dp1p * duv2.x;
            vec3 b = dp2p * duv1.y + dp1p * duv2.y;
            float im = inversesqrt(max(max(dot(t, t), dot(b, b)), 1e-24));
            return mat3(t * im, b * im, n);
        }

        // ── Realism style (RealismStyles) ──
        // Every value is an offset from photographic, so zeros -- a program nobody styled -- draw her as photographed.
        uniform vec4 uToon;       // light bands (0 = continuous), band softness, toon highlight, detail removed (0..1)
        uniform vec4 uGrade;      // saturation - 1, contrast - 1, brightness - 1, posterize levels (0 = off)
        uniform vec4 uTint;       // tint colour, amount
        uniform vec4 uInk;        // hatching, monochrome, dither, grain
        uniform vec4 uRimStyle;   // rim light colour, amount
        uniform vec4 uSpecStyle;  // specular removed (0..1), eye scale - 1
        uniform float uOutlinePass;
        uniform vec3 uOutlineInk;
        uniform float uOutlineInkOn;   // the style draws ink lines (the city inks its buildings' edges)
        float styleHash(vec2 p) { return fract(sin(dot(p, vec2(41.3, 289.1))) * 15731.743); }
        // Light in bands: each band's edge softened by the style's softness.
        float toonStep(float x) {
            float b = uToon.x;
            float f = clamp(x, 0.0, 0.999) * b;
            float i = floor(f);
            float soft = max(uToon.y, 0.002) * 0.5;
            return (i + smoothstep(0.5 - soft, 0.5 + soft, f - i)) / b;
        }
        // The style's light on a surface already lit photographically ([lit], linear): cel bands of the key over a flat
        // ambient and a hard highlight when the style is banded; its rim light either way.
        vec3 styleLight(vec3 lit, vec3 albedo, vec3 n, vec3 v, vec3 L, float sh) {
            vec3 c = lit;
            if (uToon.x > 0.5) {
                float k = toonStep(clamp(dot(n, L), 0.0, 1.0) * sh);
                vec3 amb = envDiffuse(vec3(0.0, 1.0, 0.0)) * 0.55 + envDiffuse(n) * 0.35;
                c = albedo * (KEY_COLOUR * uKeyGain * k * 0.9 + amb);
                vec3 h = normalize(L + v);
                c += KEY_COLOUR * uKeyGain * smoothstep(0.955, 0.972, dot(n, h)) * sh * uToon.z * 0.5;
            }
            float rim = pow(1.0 - clamp(abs(dot(n, v)), 0.0, 1.0), 3.0);
            return c + toLinear(uRimStyle.rgb) * rim * uRimStyle.a * mix(0.35, 0.9, sh);
        }
        float bayer4(vec2 p) {
            vec2 q = mod(floor(p), 4.0);
            float i = q.x + q.y * 4.0;
            vec4 r0 = vec4(0.0, 8.0, 2.0, 10.0), r1 = vec4(12.0, 4.0, 14.0, 6.0), r2 = vec4(3.0, 11.0, 1.0, 9.0), r3 = vec4(15.0, 7.0, 13.0, 5.0);
            vec4 row = q.y < 0.5 ? r0 : q.y < 1.5 ? r1 : q.y < 2.5 ? r2 : r3;
            float v = q.x < 0.5 ? row.x : q.x < 1.5 ? row.y : q.x < 2.5 ? row.z : row.w;
            return (v + 0.5) / 16.0;
        }
        // The picture: grade, tint, monochrome, pencil hatching, posterised colour with ordered dither (or halftone dots
        // without posterising), grain. On display colour.
        vec3 styleFinish(vec3 c) {
            float l = dot(c, vec3(0.299, 0.587, 0.114));
            c = mix(vec3(l), c, 1.0 + uGrade.x);
            c = (c - 0.5) * (1.0 + uGrade.y) + 0.5;
            c *= 1.0 + uGrade.z;
            float tl = max(dot(uTint.rgb, vec3(0.299, 0.587, 0.114)), 0.15);
            c = mix(c, c * uTint.rgb / tl, uTint.a);
            l = dot(c, vec3(0.299, 0.587, 0.114));
            c = mix(c, l * (uTint.a > 0.0 ? mix(vec3(1.0), uTint.rgb / tl, uTint.a) : vec3(1.0)), uInk.y);
            if (uInk.x > 0.0) {
                vec2 fp = gl_FragCoord.xy;
                float h1 = 1.0 - smoothstep(0.25, 0.45, abs(fract((fp.x + fp.y) / 7.0) - 0.5) * 2.0);
                float h2 = 1.0 - smoothstep(0.25, 0.45, abs(fract((fp.x - fp.y) / 7.0) - 0.5) * 2.0);
                float h3 = 1.0 - smoothstep(0.2, 0.4, abs(fract(fp.x / 5.0) - 0.5) * 2.0);
                float ink = h1 * (1.0 - smoothstep(0.45, 0.7, l)) + h2 * (1.0 - smoothstep(0.25, 0.45, l)) + h3 * (1.0 - smoothstep(0.08, 0.2, l));
                vec3 paper = mix(c, vec3(1.0), 0.6 * smoothstep(0.3, 0.9, l));
                c = mix(c, mix(paper, paper * 0.18, clamp(ink, 0.0, 1.0)), uInk.x);
            }
            if (uGrade.w > 0.5) {
                float lv = uGrade.w;
                c = floor(c * lv + 0.5 + (bayer4(gl_FragCoord.xy) - 0.5) * uInk.z) / lv;
            } else if (uInk.z > 0.0) {
                vec2 cell = fract(gl_FragCoord.xy / 6.0) - 0.5;
                float dotR = sqrt(clamp(1.0 - l, 0.0, 1.0)) * 0.55;
                c = mix(c, c * (1.0 - 0.75 * (1.0 - smoothstep(dotR - 0.08, dotR + 0.08, length(cell)))), uInk.z);
            }
            c += (styleHash(gl_FragCoord.xy) - 0.5) * uInk.w * 0.25;
            return clamp(c, 0.0, 1.0);
        }
    """.trimIndent()

    val BODY_VERTEX = """
        #version 300 es
        in vec3 aPos;
        in vec3 aNormal;
        in vec2 aUv;
        in vec3 aFold;
        in float aHair;
        in float aPart;
        in float aArm;
        in float aUvScale;
        in vec3 aFace;
        out vec3 vFace;
        uniform mat4 uMvp;
        uniform mat4 uModel;
        uniform mat3 uNormalMatrix;
        uniform float uFold;
        out float vUvScale;
        out vec3 vNormal;
        out vec2 vUv;
        out vec3 vWorld;
        out vec3 vRest;
        out float vFolded;
        out float vPart;
        out vec2 vLeg;
        out vec3 vViewRest;
        uniform vec3 uEye;
        uniform float uOutline;   // ink-outline pass: the surface pushed out this far (metres), its back faces drawn
        $ANIMATE
        void main() {
            float folding = uFold * step(0.5, aHair);
            vec3 rest = mix(aPos, aFold, folding);
            vec3 p = rest;
            vec3 n = aNormal;
            // A tangent frame at rest, carried through the same motion as the point: the two frames give the rigid
            // turn here (the head's, near the eyes), which takes the camera's direction back into rest space.
            vec3 n0 = normalize(aNormal + vec3(1e-6));
            vec3 t0 = normalize(abs(n0.y) < 0.9 ? cross(n0, vec3(0.0, 1.0, 0.0)) : cross(n0, vec3(1.0, 0.0, 0.0)));
            vec3 t = t0;
            animate(p, n, t, aArm);
            vLeg = gLeg;
            p += normalize(n + vec3(1e-6)) * uOutline;
            vec3 n1 = normalize(n + vec3(1e-6));
            vec3 t1 = normalize(t - n1 * dot(t, n1) + vec3(1e-6));
            mat3 f0 = mat3(t0, n0, cross(t0, n0));
            mat3 f1 = mat3(t1, n1, cross(t1, n1));
            vec3 viewModel = transpose(mat3(uModel)) * (uEye - (uModel * vec4(p, 1.0)).xyz);
            vViewRest = f0 * (transpose(f1) * viewModel);
            vRest = rest;
            vUvScale = aUvScale;
            vFace = aFace;
            vFolded = folding;
            vPart = aPart;
            vNormal = uNormalMatrix * n;
            vUv = aUv;
            vWorld = (uModel * vec4(p, 1.0)).xyz;
            gl_Position = uMvp * vec4(p, 1.0);
        }
    """.trimIndent()

    val BODY_FRAGMENT = """
        #version 300 es
        precision highp float;
        in vec3 vNormal;
        in vec2 vUv;
        in vec3 vWorld;
        in vec3 vRest;
        in float vFolded;
        in float vPart;
        in vec2 vLeg;
        uniform float uGaitOn;
        in float vUvScale;
        in vec3 vFace;
        // Her face's own texture (a projection, see ScanDraw.FACE_EXTENT) and where it holds.
        uniform sampler2D uFaceTex;
        uniform sampler2D uFaceWeight;
        uniform float uFaceOn;
        uniform float uFlush;
        // The scan's surface: its normal map, baked occlusion/curvature/thickness, and the skin's tiled micro-detail.
        uniform sampler2D uNormalMap;
        uniform sampler2D uSurface;
        uniform sampler2D uSkinDetail;
        uniform float uNormalFlipY;
        // A grown hairstyle is on (the vertex shader folds the scan's own hair away under it).
        uniform float uFold;
        in vec3 vViewRest;
        uniform mat4 uModel;
        // The eyeballs: centres (rest space), radius, the pupil's opening (sympathetic arousal) and the iris colour.
        uniform vec3 uEyeCL;
        uniform vec3 uEyeCR;
        uniform float uEyeRad;
        uniform float uPupil;
        uniform vec3 uIrisColour;
        uniform sampler2D uAlbedo;
        uniform sampler2D uMask;
        uniform vec3 uEye;
        uniform vec3 uKeyDir;
        uniform vec3 uRimColour;
        uniform float uTime;
        // Face frame, in rest space.
        uniform vec3 uFaceO;
        uniform vec3 uFaceR;
        uniform vec3 uFaceU;
        uniform vec3 uFaceF;
        uniform float uIod;
        uniform vec2 uEyeL;
        uniform vec2 uEyeR;
        uniform float uNeckY;
        uniform float uChinY;
        uniform float uBlink;
        uniform vec2 uGaze;         // the eyes in the orbit: yaw (+ to her right), pitch (+ up), degrees
        uniform vec3 uLidColour;
        uniform vec3 uSkinColour;
        uniform float uSuitLum;
        // Body editor: per-channel skin gain (linear light), and the eye opening's scale x, y and roll.
        uniform vec3 uSkinGain;
        uniform vec3 uEyeShape;
        // Hair colour.
        uniform float uHairOn;
        uniform vec3 uHairOrig;
        uniform vec3 uHairBase;
        uniform vec3 uHairHi;
        uniform float uHairHiAmt;
        uniform vec3 uHairEnds;
        uniform float uHairEndsStart;
        uniform float uCrownY;
        uniform float uHairLowY;
        // Makeup: per slot, colour + intensity, second colour + style, finish (gloss, sparkle, size, on).
        uniform vec4 uMkA[$MAKEUP_SLOTS];
        uniform vec4 uMkB[$MAKEUP_SLOTS];
        uniform vec4 uMkC[$MAKEUP_SLOTS];
        out vec4 outColour;
        $LIGHT

        const int FOUNDATION = 0; const int CONCEALER = 1; const int CORRECTOR = 2; const int CONTOUR = 3;
        const int BRONZER = 4; const int BLUSH = 5; const int HIGHLIGHTER = 6; const int SETTING = 7;
        const int EYESHADOW = 8; const int EYELINER = 9; const int LASHES = 10; const int MASCARA = 11;
        const int BROW_PENCIL = 12; const int BROW_POWDER = 13; const int BROW_GEL = 14;
        const int LIPSTICK = 15; const int LIP_GLOSS = 16; const int LIP_LINER = 17; const int LIP_STAIN = 18;
        const int FRECKLES = 19; const int GLITTER = 20;

        float lum(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
        float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
        float blob(vec2 p, vec2 c, vec2 r) { return 1.0 - smoothstep(0.55, 1.0, length((p - c) / r)); }
        float band(float d, float w, float soft) { return 1.0 - smoothstep(w, w + soft, abs(d)); }

        // Paints [colour] over [base] by [amount], keeping the base's shading so makeup sits in the skin.
        // A pigment can tint skin and deepen it, but not bleach it: past 1.4x the skin's own luminance a light shade is
        // held to that brightness, keeping its hue. Otherwise a nude lipstick or a pearl highlighter -- chosen by the
        // look, not the skin -- painted pastel patches on dark skin.
        vec3 paint(vec3 base, vec3 colour, float amount, float baseLum) {
            vec3 shaded = colour * clamp(lum(base) / max(baseLum, 0.05), 0.55, 1.25);
            float cap = max(lum(base), 0.02) * 1.4;
            float l = lum(shaded);
            if (l > cap) shaded *= cap / l;
            return mix(base, shaded, clamp(amount, 0.0, 1.0));
        }

        bool on(int i) { return uMkC[i].w > 0.5; }

        // ── Eyes ──
        // The eye opening at a real eye's size: about 0.49 of the interocular distance wide and 0.16 tall (a
        // palpebral fissure of ~30 x 10 mm at 62 mm apart). The scan's painted eyes are bigger -- a doll's -- so the
        // ring between the scan's painted eye (SCAN_EA, SCAN_EB) and the real opening is drawn as eyelid skin.
        const float EA = 0.245;  // eye opening half-width, interocular units
        const float EB = 0.088;  // and half-height
        const float SCAN_EA = 0.31;
        const float SCAN_EB = 0.115;
        // A relaxed upper lid covers the top of the iris (1-2 mm): at rest the lid is this far down its blink. An eye
        // whose lid sits above the iris -- white showing over it -- reads as a stare.
        const float LID_REST = 0.14;

        float eyeTop(float ex) { return EB * sqrt(max(0.0, 1.0 - (ex / EA) * (ex / EA))); }

        // Into the frame of the eye as reshaped: unrolled and unscaled, so the opening, lid, lashes and
        // liner fit the chosen eye shape.
        vec2 eyeLocal(vec2 e) {
            float c = cos(-uEyeShape.z), s = sin(-uEyeShape.z);
            return vec2(e.x * c - e.y * s, e.x * s + e.y * c) / max(uEyeShape.xy, vec2(0.3));
        }

        // The lid's skin in this look's skin tone. The scan's own lid colour is porcelain; painted as it is, the lid
        // and the ring around the eye stood out as a pale smear on every darker skin, down onto the cheekbone.
        vec3 lidColour() { return pow(pow(max(uLidColour, vec3(0.0)), vec3(2.2)) * uSkinGain, vec3(1.0 / 2.2)); }

        // Everything around one eye. E is eye-local: +x towards the outer corner, +y up.
        vec3 eyeArea(vec3 c, vec2 E, float baseLum, inout float gloss, inout float sparkle) {
            vec3 lidSkin = lidColour();
            float opening = length(E / vec2(EA, EB));
            float inEye = 1.0 - step(1.0, opening);
            float top = eyeTop(E.x);
            // The blink: a lid coming down from the top edge of the opening.
            float lidEdge = mix(top, -top, max(uBlink, LID_REST));
            float lid = inEye * step(lidEdge, E.y);
            if (lid > 0.5) {
                // The lid is a curved fold of skin: darker where it rolls under to the lashes, lit where it turns up.
                float up = clamp((E.y - lidEdge) / max(0.01, top - lidEdge + 0.02), 0.0, 1.0);
                c = lidSkin * mix(0.72, 1.02, smoothstep(0.0, 0.6, up));
            }
            // The scan's painted eye beyond the real opening: lid skin. Above, the upper lid's fold with its crease
            // in shadow; below, the lower lid, a little darker towards the eye.
            // Feathered at its rim, so the ring never shows as an outline of its own.
            float scanEye = 1.0 - smoothstep(0.82, 1.0, length(E / vec2(SCAN_EA, SCAN_EB)));
            if (scanEye > 0.0 && inEye < 0.5) {
                vec3 skin;
                if (E.y > 0.0) {
                    float crease = band(E.y - top - 0.055, 0.012, 0.02);
                    skin = lidSkin * (1.0 - 0.22 * crease) * mix(0.8, 1.0, smoothstep(top, top + 0.03, E.y));
                } else {
                    skin = lidSkin * mix(0.86, 0.98, smoothstep(-top, -top - 0.03, E.y));
                }
                c = mix(c, skin, scanEye);
            }
            float aboveLid = step(top, E.y) + lid;
            float lidEdgeY = mix(top, lidEdge, inEye);

            if (on(EYESHADOW)) {
                vec4 a = uMkA[EYESHADOW]; vec4 b = uMkB[EYESHADOW]; vec4 f = uMkC[EYESHADOW];
                int style = int(b.w + 0.5);
                float s = f.z;
                float m = 0.0;
                vec3 col = a.rgb;
                float lidShape = blob(E, vec2(0.02, 0.09), vec2(0.36, 0.15) * s) * aboveLid;
                if (style == 0) m = lidShape;
                else if (style == 1) m = blob(E, vec2(0.05, 0.05), vec2(0.42, 0.22) * s) * (aboveLid + (1.0 - inEye) * step(E.y, 0.0) * 0.6);
                else if (style == 2) { m = lidShape; float crease = band(E.y - 0.17 - 0.03 * E.x, 0.03, 0.03) * band(E.x, 0.36, 0.06); col = mix(a.rgb, b.rgb, crease); m = max(m, crease); }
                else if (style == 3) { m = lidShape; col = mix(a.rgb, b.rgb, blob(E, vec2(0.0, 0.07), vec2(0.13, 0.08))); }
                else if (style == 4) m = max(lidShape * 0.5, smoothstep(0.0, 0.25, E.x) * blob(E, vec2(0.22, 0.07), vec2(0.22, 0.18) * s) * aboveLid);
                else if (style == 5) { m = lidShape; col = mix(a.rgb, b.rgb, smoothstep(-0.2, 0.25, E.x)); }
                else if (style == 6) m = band(E.y - 0.21 - 0.08 * E.x, 0.012 * s, 0.01) * band(E.x, 0.42, 0.04) + lidShape * 0.35;
                else if (style == 7) m = blob(E, vec2(0.0, 0.03), vec2(0.38, 0.18) * s);
                else if (style == 8) { m = lidShape * 0.6; float inner = blob(E, vec2(-0.27, 0.01), vec2(0.07, 0.06)); col = mix(a.rgb, b.rgb, inner); m = max(m, inner); }
                else m = max(lidShape, step(0.2, E.x) * band(E.y - (E.x - 0.2) * 0.6 - 0.06, 0.035, 0.02) * band(E.x - 0.35, 0.16, 0.02));
                m *= (1.0 - inEye * (1.0 - lid));
                c = paint(c, col, m * a.w, baseLum);
                gloss = max(gloss, f.x * m);
                sparkle = max(sparkle, f.y * m);
            }

            float lashShade = 0.0;
            if (on(LASHES) || on(MASCARA)) {
                vec4 a = on(LASHES) ? uMkA[LASHES] : uMkA[MASCARA];
                int style = on(LASHES) ? int(uMkB[LASHES].w + 0.5) : 0;
                // Seen from the front a lash points at the camera, so it shows only a few millimetres of its length:
                // a dense dark line at the lid margin and a fringe of fine, uneven tips -- never a comb on the lid.
                float len = 0.032 * (on(LASHES) ? uMkC[LASHES].z : 0.8) * (on(MASCARA) ? 1.2 : 1.0);
                if (style == 3 || style == 1) len *= 1.0 + 1.0 * smoothstep(-0.1, 0.3, E.x);
                if (style == 2) len *= 1.0 + 0.5 * (1.0 - abs(E.x) / EA);
                if (style == 4 || style == 7) len *= 1.4;
                float span = 1.0 - smoothstep(EA * 0.98, EA * 1.06, abs(E.x));
                // Shorter at the inner corner, longest past the middle, short again at the outer corner.
                float along = E.x / EA;
                len *= mix(0.45, 1.0, smoothstep(-1.0, -0.2, along)) * mix(1.0, 0.7, smoothstep(0.7, 1.0, along));
                float h = E.y - lidEdgeY;
                float root = band(h - 0.003, 0.004, 0.005) * span;
                // Each lash its own length and lean, swept towards the outer corner; mascara clumps them.
                float density = (style == 5) ? 34.0 : (style == 1 ? 60.0 : 90.0);
                float lean = 0.35 + 0.9 * smoothstep(-0.4, 1.0, along);
                float xl = (E.x - h * lean) * density;
                float id = floor(xl);
                float r = hash(vec2(id, 3.7));
                float myLen = len * mix(0.55, 1.0, r);
                float t = clamp(h / max(myLen, 1e-4), 0.0, 1.0);
                float w = mix(0.24, 0.04, t) * (on(MASCARA) ? 1.4 : 1.0);
                float d = abs(fract(xl) - 0.5 + 0.18 * (hash(vec2(id, 9.1)) - 0.5));
                float strand = (1.0 - smoothstep(w, w + 0.1, d)) * step(0.0, h) * (1.0 - smoothstep(0.75, 1.0, t)) * span;
                float bottom = 0.0;
                if (style == 9) {
                    float hb = -eyeTop(E.x) - E.y;
                    float xb = (E.x - hb * lean * 0.5) * 70.0;
                    float tb = clamp(hb / (len * 0.4), 0.0, 1.0);
                    bottom = (1.0 - smoothstep(0.12, 0.2, abs(fract(xb) - 0.5))) * step(0.0, hb) * (1.0 - tb) * step(abs(E.x), EA * 0.9);
                }
                lashShade = max(max(root, strand * mix(0.95, 0.55, t)), bottom * 0.7) * a.w;
                c = mix(c, a.rgb * 0.6, lashShade);
            }

            if (on(EYELINER)) {
                vec4 a = uMkA[EYELINER]; int style = int(uMkB[EYELINER].w + 0.5); float s = uMkC[EYELINER].z;
                float thick = 0.016 * s;
                if (style == 2) thick *= 1.5;
                if (style == 3) thick *= 0.45;
                float upper = step(abs(E.x), EA) * band(E.y - lidEdgeY - thick * 0.5, thick * 0.5, 0.006);
                float lower = step(abs(E.x), EA) * band(E.y + eyeTop(E.x) + thick * 0.4, thick * 0.4, 0.006);
                float wingLen = (style == 1) ? 0.13 : (style == 2) ? 0.19 : (style == 5) ? 0.14 : (style == 7) ? 0.1 : 0.0;
                float wingSlope = (style == 7) ? -0.25 : 0.5;
                float wx = E.x - EA * 0.92;
                float wing = step(0.0, wx) * step(wx, wingLen) * band(E.y - (0.01 + wx * wingSlope), thick * 0.5 * (1.0 - wx / max(wingLen, 0.01)), 0.005);
                float m = upper + wing;
                if (style == 4) m = blob(E, vec2(0.0, 0.0), vec2(EA * 1.15, EB * 1.7)) * (1.0 - inEye * (1.0 - lid)) * 0.7;
                if (style == 5) m += step(0.0, wx) * step(wx, 0.08) * band(E.y + 0.03 + wx * 0.2, 0.006, 0.004);
                if (style == 6) m += band(E.y - 0.22 - 0.06 * E.x, 0.006, 0.004) * band(E.x, 0.38, 0.03);
                if (style == 8) m = band(E.y - 0.2 - 0.05 * E.x, 0.007, 0.004) * band(E.x, 0.36, 0.03);
                if (style == 9) m = lower + step(0.0, wx) * step(wx, 0.1) * band(E.y + 0.04 + wx * 0.1, 0.008, 0.004);
                if (style == 2) m += lower * 0.6;
                c = mix(c, a.rgb, clamp(m, 0.0, 1.0) * a.w);
                gloss = max(gloss, uMkC[EYELINER].x * m);
            }
            // The lash line: the lid's edge is dark (lashes, and the lid's shadow on the eye), on an open eye as on a
            // closed one; a softer line along the lower lid.
            c = mix(c, vec3(0.07, 0.05, 0.045), band(E.y - lidEdge, 0.007, 0.008) * step(abs(E.x), EA) * 0.9);
            c = mix(c, vec3(0.25, 0.17, 0.15), band(E.y + top, 0.004, 0.008) * step(abs(E.x), EA * 0.9) * 0.45);
            return c;
        }

        // An eyeball, ray-cast: the ray from the camera through this point of the eye's opening meets a sphere behind
        // it. Sclera, then -- seen through the cornea, refracted -- the iris in its recessed plane with its fibres,
        // collarette and limbal ring, and the pupil; lit softly, shadowed by the upper lid and into the corners, with
        // the tear film's sharp highlight and the softbox's catchlight. Returns linear colour.
        vec3 eyeShade(vec3 ro, vec3 rd, vec3 C, float R, vec3 A, vec3 keyR, vec2 E, float top) {
            vec3 o = ro - rd * (4.0 * R);
            vec3 oc = o - C;
            float b = dot(oc, rd);
            float cc = dot(oc, oc) - R * R;
            float h = b * b - cc;
            if (h < 0.0) return vec3(0.045, 0.024, 0.02);
            vec3 P = o + rd * (-b - sqrt(h));
            vec3 N = normalize(P - C);
            float ang = acos(clamp(dot(N, A), -1.0, 1.0));
            const float IRIS = 0.53;
            vec3 planeC = C + A * R * 0.83;
            vec3 rr = refract(rd, N, 1.0 / 1.376);
            float den = dot(rr, A);
            vec3 X = P + rr * (dot(planeC - P, A) / (abs(den) > 1e-4 ? den : -1e-4));
            vec3 bx = normalize(cross(A, abs(A.y) < 0.9 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0)));
            vec3 by = cross(A, bx);
            vec2 ip = vec2(dot(X - planeC, bx), dot(X - planeC, by)) / (R * sin(IRIS));
            float r = length(ip);
            float phi = atan(ip.y, ip.x);
            float pupilR = mix(0.24, 0.55, clamp(uPupil, 0.0, 1.0));
            vec3 sclera = mix(vec3(0.86, 0.82, 0.78), vec3(0.80, 0.62, 0.58), smoothstep(0.8, 1.5, ang));
            float vein = smoothstep(0.93, 1.0, hash(vec2(floor(phi * 40.0), floor(ang * 25.0)))) * smoothstep(0.9, 1.5, ang);
            sclera = mix(sclera, vec3(0.62, 0.24, 0.2), vein * 0.35);
            vec3 albedo = sclera;
            if (ang < IRIS + 0.06 && r < 1.08) {
                float fib = 0.5 + 0.5 * sin(phi * 61.0 + 2.5 * hash(vec2(floor(phi * 30.0), 1.0)) + r * 9.0);
                float speck = hash(vec2(floor(phi * 90.0), floor(r * 12.0)));
                vec3 iris = uIrisColour * (0.5 + 0.3 * fib + 0.2 * speck);
                float collar = 1.0 - smoothstep(0.0, 0.07, abs(r - pupilR - 0.13));
                iris = mix(iris, uIrisColour * 1.4 + vec3(0.07, 0.05, 0.0), collar * 0.55);
                iris *= 1.0 - 0.72 * smoothstep(0.8, 1.0, r);
                albedo = mix(iris, vec3(0.012), 1.0 - smoothstep(pupilR - 0.025, pupilR + 0.025, r));
                albedo = mix(albedo, sclera * 0.85, smoothstep(0.97, 1.08, r));
            }
            // The upper lid shades the eye below it (and its lashes): darkest at the lid, gone a third of the way down.
            float lidY = mix(top, -top, max(uBlink, LID_REST));
            float lid = mix(0.22, 1.0, smoothstep(lidY + 0.004, lidY - 0.09, E.y));
            float corner = mix(0.5, 1.0, 1.0 - smoothstep(0.65, 1.0, abs(E.x) / EA));
            float shade = lid * corner;
            vec3 col = toLinear(albedo) * (KEY_COLOUR * uKeyGain * max(dot(N, keyR), 0.0) * 0.5 + envDiffuse(N)) * 0.75 * shade;
            vec3 rf = reflect(rd, N);
            // The tear film is a mirror: the room (its window) and the sun's sharp highlight.
            float fres = 0.02 + 0.98 * pow(1.0 - max(dot(N, -rd), 0.0), 5.0);
            float spec = ggx(N, keyR, -rd, 0.07, 0.02) * 2.2;
            float box = smoothstep(0.84, 0.91, dot(rf, normalize(keyR + vec3(0.0, 0.3, 0.0))));
            col += envSpecular(rf, 0.25) * (0.05 + fres) * mix(0.5, 1.0, lid);
            col += KEY_COLOUR * uKeyGain * (spec * 0.25 + box * 0.6) * mix(0.55, 1.0, lid);
            return col;
        }

        void main() {
            // Walking: the scan joins the inner thighs where they touched; a face whose corners went with both legs,
            // all below the crotch, is one of those bridges -- stretched across the stride, so not drawn.
            if (uGaitOn > 0.0 && vLeg.y > 0.999 && vLeg.x > 0.01 && vLeg.x < 0.99) discard;
            // Gaze: inside each eye's opening the scanned eye is looked up displaced, so the iris turns where she
            // looks. The displacement is in the eye's own frame, carried into texture space by the screen-space
            // derivatives (computed for every fragment: derivatives need uniform control flow).
            vec3 dg = vRest - uFaceO;
            vec3 qg = vec3(dot(dg, uFaceR), dot(dg, uFaceU), dot(dg, uFaceF)) / uIod;
            vec2 elg = vec2(-(qg.x - uEyeL.x), qg.y - uEyeL.y);
            vec2 erg = vec2(qg.x - uEyeR.x, qg.y - uEyeR.y);
            bool leftEye = length(elg) < length(erg);
            vec2 eg = leftEye ? elg : erg;
            mat2 jUv = mat2(dFdx(vUv), dFdy(vUv));
            mat2 jE = mat2(dFdx(eg), dFdy(eg));
            float detE = jE[0][0] * jE[1][1] - jE[0][1] * jE[1][0];
            vec2 look = vec2(clamp(uGaze.x / 30.0, -1.0, 1.0) * 0.10 * (leftEye ? -1.0 : 1.0), clamp(uGaze.y / 25.0, -1.0, 1.0) * 0.04);
            float inOpening = (vPart > 0.5 && vPart < 1.5) ? 1.0 - smoothstep(0.85, 1.0, length(eyeLocal(eg) / vec2(EA, EB))) : 0.0;
            vec2 shift = abs(detE) > 1e-12 ? jUv * (inverse(jE) * look) : vec2(0.0);
            vec2 uv = vUv - shift * inOpening;
            if (uOutlinePass > 0.5) { outColour = vec4(styleFinish(uOutlineInk), 1.0); return; }
            // A style that paints flat colour reads the scan's colour blurred (a high mip): the pores and the light
            // photographed into it go; its colours stay.
            vec4 tex = texture(uAlbedo, uv, uToon.w * 6.0);
            // The scan's colour was photographed under studio light: its creases are already dark, and the renderer
            // occludes them again. Half the baked occlusion is divided back out -- the skin's own colour, de-lit.
            tex.rgb = min(tex.rgb / mix(1.0, max(texture(uSurface, vUv).r, 0.3), 0.5), vec3(1.0));
            vec4 mask = texture(uMask, vUv);
            float eyeW = 0.0;
            vec3 eyeLin = vec3(0.0);
            if (vPart > 0.5 && vPart < 1.5) {
                vec2 elx = eyeLocal(elg);
                vec2 erx = eyeLocal(erg);
                bool left = length(elx / vec2(EA, EB)) < length(erx / vec2(EA, EB));
                vec2 E = left ? elx : erx;
                float opening = length(E / vec2(EA, EB));
                float top = eyeTop(E.x);
                bool underLid = E.y > mix(top, -top, max(uBlink, LID_REST));
                if (opening < 1.0 && !underLid) {
                    eyeW = 1.0 - smoothstep(0.86, 1.0, opening);
                    vec3 A = normalize(uFaceF + uFaceR * tan(radians(clamp(uGaze.x, -35.0, 35.0))) + uFaceU * tan(radians(clamp(uGaze.y, -25.0, 25.0))));
                    vec3 keyR = normalize(transpose(mat3(uModel)) * uKeyDir);
                    eyeLin = eyeShade(vRest, normalize(-vViewRest), left ? uEyeCL : uEyeCR, uEyeRad, A, keyR, E, top);
                }
            }
            vec3 c = tex.rgb;
            // The face at four times the atlas's detail, blended in where the projection meets the face squarely.
            if (uFaceOn > 0.5 && vFace.z > 0.001) {
                float w = vFace.z * texture(uFaceWeight, vFace.xy).r;
                c = mix(c, texture(uFaceTex, vFace.xy, uToon.w * 5.0).rgb, w);
            }
            // Skin colour, before any makeup goes on: a per-channel gain in linear light, which keeps
            // every freckle, pore and shadow of the scan. Not on the lips, brows or the eyes themselves.
            {
                float eyeIn = 0.0;
                if (vPart > 0.5 && vPart < 1.5) {
                    vec3 d0 = vRest - uFaceO;
                    vec3 q0 = vec3(dot(d0, uFaceR), dot(d0, uFaceU), dot(d0, uFaceF)) / uIod;
                    vec2 el0 = eyeLocal(vec2(-(q0.x - uEyeL.x), q0.y - uEyeL.y));
                    vec2 er0 = eyeLocal(vec2(q0.x - uEyeR.x, q0.y - uEyeR.y));
                    eyeIn = 1.0 - smoothstep(0.9, 1.05, min(length(el0 / vec2(EA, EB)), length(er0 / vec2(EA, EB))));
                }
                // The brows keep their own colour, but only the hairs: the brow mask's soft fringe is skin, and leaving
                // it ungained drew a porcelain halo round the brows of every look whose skin is not the scan's. The lips
                // take the skin's tone too (lips are darker on darker skin); left out, the lip mask's whole soft blur kept
                // the scan's colour -- a pale patch round the mouth that read as lipstick spilling past the lips.
                float skinW = (1.0 - eyeIn) * (1.0 - 0.8 * smoothstep(0.5, 0.9, mask.a));
                c = pow(pow(max(c, vec3(0.0)), vec3(2.2)) * mix(vec3(1.0), uSkinGain, skinW), vec3(1.0 / 2.2));
            }
            float baseLum = lum(c);
            float gloss = 0.0;
            float sparkle = 0.0;
            bool head = vPart > 0.5 && vPart < 1.5;

            // Hair the scan grew, folded out of the way under a different hairstyle.
            if (vFolded > 0.5) {
                c = vRest.y > uChinY + 0.02 ? (uHairOn > 0.5 ? uHairBase : uHairOrig) * 0.35 : uSkinColour * clamp(baseLum / max(uSuitLum, 0.05), 0.75, 1.1);
            } else {
                // Hair colour, keeping every strand's light and shade.
                if (uHairOn > 0.5 && mask.r > 0.02) {
                    float along = clamp((uCrownY - vRest.y) / max(0.05, uCrownY - uHairLowY), 0.0, 1.0);
                    vec3 target = mix(uHairBase, uHairEnds, smoothstep(uHairEndsStart, min(1.0, uHairEndsStart + 0.35), along));
                    float streak = step(1.0 - uHairHiAmt, hash(floor(vec2(vRest.x * 260.0 + vRest.z * 260.0, vRest.y * 18.0))));
                    target = mix(target, uHairHi, streak * step(0.001, uHairHiAmt));
                    vec3 shaded = target * clamp(baseLum / max(lum(uHairOrig), 0.04), 0.25, 2.2);
                    c = mix(c, shaded, mask.r);
                    gloss = max(gloss, 0.35 * mask.r);
                }
            }

            // The face: makeup, brows, lips and the blink.
            vec3 d = vRest - uFaceO;
            vec3 q = vec3(dot(d, uFaceR), dot(d, uFaceU), dot(d, uFaceF)) / uIod;
            // Under a grown hairstyle the scalp takes the hair's colour, darkest at the roots, as a real scalp under
            // hair reads (and as every hair-card character's scalp texture does): without it, skin shows between
            // the strands and the hair looks like a net. The hairline: above the forehead (curving down to the
            // temples), and all of the back of the head above the nape; never the ears or the face.
            if (head && uFold > 0.5 && vFolded < 0.5) {
                float front = smoothstep(1.02, 1.28, q.y - 0.16 * q.x * q.x);
                float back = smoothstep(-0.55, -0.95, q.z) * smoothstep(uNeckY + 0.05, uNeckY + 0.11, vRest.y);
                float ear = step(1.2, abs(q.x)) * step(-0.8, q.y) * step(q.y, 0.55) * step(-0.7, q.z) * step(q.z, 0.25);
                float scalp = clamp(max(front, back), 0.0, 1.0) * (1.0 - ear);
                vec3 root = (uHairOn > 0.5 ? uHairBase : uHairOrig) * 0.55;
                c = mix(c, root * clamp(baseLum / max(uSuitLum, 0.05), 0.7, 1.15), scalp);
            }
            if (head && q.z > -0.9 && vFolded < 0.5 && mask.r < 0.5) {
                float skin = mask.g * (1.0 - mask.b) * (1.0 - mask.a);
                float sideX = abs(q.x);
                // Phase 12: a flush -- heat or embarrassment dilating the cheeks' vessels -- under any makeup.
                if (uFlush > 0.001) {
                    float fm = blob(vec2(sideX, q.y), vec2(0.62, -0.5), vec2(0.38, 0.28)) + 0.35 * blob(q.xy, vec2(0.0, -0.3), vec2(0.25, 0.2));
                    c = mix(c, c * vec3(1.10, 0.84, 0.84), clamp(uFlush * fm, 0.0, 1.0) * skin);
                }
                if (on(FOUNDATION)) c = paint(c, uMkA[FOUNDATION].rgb, skin * uMkA[FOUNDATION].w * 0.85, baseLum);
                if (on(CORRECTOR)) {
                    float m = blob(vec2(sideX, q.y), vec2(0.5, -0.2), vec2(0.28, 0.12));
                    c = paint(c, uMkA[CORRECTOR].rgb, skin * m * uMkA[CORRECTOR].w * 0.4, baseLum);
                }
                if (on(CONCEALER)) {
                    float m = blob(vec2(sideX, q.y), vec2(0.48, -0.2), vec2(0.3, 0.13)) + blob(q.xy, vec2(0.0, -0.35), vec2(0.12, 0.25)) * 0.5;
                    c = paint(c, uMkA[CONCEALER].rgb, skin * m * uMkA[CONCEALER].w * 0.7, baseLum);
                }
                if (on(CONTOUR)) {
                    int style = int(uMkB[CONTOUR].w + 0.5);
                    float cheek = band(q.y + 0.62 - (sideX - 0.6) * 0.45, 0.07, 0.06) * smoothstep(0.35, 0.6, sideX) * (1.0 - smoothstep(1.1, 1.3, sideX));
                    float jaw = band(q.y + 1.55 - pow(sideX, 2.0) * 0.5, 0.05, 0.06);
                    float nose = band(sideX - 0.13, 0.025, 0.02) * step(-0.75, q.y) * step(q.y, -0.1);
                    float m = style == 0 ? cheek : style == 1 ? max(cheek, jaw) : style == 2 ? nose : max(max(cheek, jaw), nose);
                    c = paint(c, uMkA[CONTOUR].rgb, skin * m * uMkA[CONTOUR].w * 0.55, baseLum);
                }
                if (on(BRONZER)) {
                    int style = int(uMkB[BRONZER].w + 0.5);
                    float sunkissed = blob(q.xy, vec2(0.0, -0.45), vec2(0.85, 0.16)) + blob(q.xy, vec2(0.0, 0.85), vec2(0.6, 0.15));
                    float sculpted = band(q.y + 0.5 - (sideX - 0.6) * 0.35, 0.09, 0.08) * smoothstep(0.4, 0.7, sideX);
                    float three = blob(vec2(sideX, q.y), vec2(0.95, 0.35), vec2(0.18, 0.3)) + sculpted + blob(vec2(sideX, q.y), vec2(0.75, -1.25), vec2(0.25, 0.15));
                    float allOver = smoothstep(0.55, 1.15, length(q.xy / vec2(1.0, 1.4)));
                    float cheekbone = blob(vec2(sideX, q.y), vec2(0.7, -0.38), vec2(0.32, 0.1));
                    float m = style == 0 ? sunkissed : style == 1 ? sculpted : style == 2 ? three : style == 3 ? allOver : cheekbone;
                    c = paint(c, uMkA[BRONZER].rgb, skin * clamp(m, 0.0, 1.0) * uMkA[BRONZER].w * 0.5, baseLum);
                    sparkle = max(sparkle, uMkC[BRONZER].y * m * 0.4);
                }
                if (on(BLUSH)) {
                    int style = int(uMkB[BLUSH].w + 0.5);
                    vec2 s = vec2(sideX, q.y);
                    float m = style == 0 ? blob(s, vec2(0.52, -0.62), vec2(0.24, 0.2))
                            : style == 1 ? blob(s, vec2(0.72, -0.45), vec2(0.3, 0.14))
                            : style == 2 ? blob(s, vec2(0.85, -0.3), vec2(0.22, 0.42))
                            : style == 3 ? blob(q.xy, vec2(0.0, -0.5), vec2(0.8, 0.15))
                            : style == 4 ? blob(s, vec2(0.66, -0.42), vec2(0.34, 0.12))
                            : blob(s, vec2(0.48, -0.66), vec2(0.18, 0.16));
                    c = paint(c, uMkA[BLUSH].rgb, skin * m * uMkA[BLUSH].w * 0.6, baseLum);
                    gloss = max(gloss, uMkC[BLUSH].x * m * 0.5);
                    sparkle = max(sparkle, uMkC[BLUSH].y * m * 0.5);
                }
                if (on(HIGHLIGHTER)) {
                    int style = int(uMkB[HIGHLIGHTER].w + 0.5);
                    vec2 s = vec2(sideX, q.y);
                    float cheek = blob(s, vec2(0.64, -0.32), vec2(0.26, 0.08));
                    float nose = blob(q.xy, vec2(0.0, -0.45), vec2(0.05, 0.28)) + blob(q.xy, vec2(0.0, -0.98), vec2(0.07, 0.04));
                    float brow = blob(s, vec2(0.55, 0.22), vec2(0.22, 0.06));
                    float m = style == 0 ? cheek : style == 1 ? cheek + nose + blob(q.xy, vec2(0.0, 0.7), vec2(0.18, 0.15)) + blob(q.xy, vec2(0.0, -1.55), vec2(0.15, 0.08)) : style == 2 ? nose : brow;
                    m = clamp(m, 0.0, 1.0) * skin;
                    // A sheen on the skin, in proportion to it: a fixed lift (c + colour) was invisible on fair skin
                    // and a pale patch on the cheekbones of dark skin. The gloss below does the rest.
                    c = mix(c, c * (1.0 + uMkA[HIGHLIGHTER].rgb * 0.55), m * uMkA[HIGHLIGHTER].w);
                    gloss = max(gloss, m * 0.9);
                    sparkle = max(sparkle, uMkC[HIGHLIGHTER].y * m);
                }
                if (on(FRECKLES)) {
                    int style = int(uMkB[FRECKLES].w + 0.5);
                    float region = style == 3 ? blob(q.xy, vec2(0.0, -0.5), vec2(0.75, 0.22)) : blob(q.xy, vec2(0.0, -0.45), vec2(1.0, 0.4));
                    float density = style == 0 ? 0.93 : style == 2 ? 0.8 : 0.88;
                    vec2 cell = floor(q.xy * 34.0);
                    float dot1 = step(density, hash(cell)) * (1.0 - smoothstep(0.15, 0.35, length(fract(q.xy * 34.0) - 0.5)));
                    c = mix(c, c * uMkA[FRECKLES].rgb * 1.3, dot1 * region * skin * uMkA[FRECKLES].w);
                }
                if (on(GLITTER)) {
                    int style = int(uMkB[GLITTER].w + 0.5);
                    vec2 s = vec2(sideX, q.y);
                    float region = style == 0 ? blob(s, vec2(0.65, -0.32), vec2(0.3, 0.1)) : style == 1 ? blob(s, vec2(0.5, -0.2), vec2(0.28, 0.08)) : style == 2 ? blob(s, vec2(0.95, 0.25), vec2(0.15, 0.25)) : blob(q.xy, vec2(0.0, -0.45), vec2(0.8, 0.3));
                    sparkle = max(sparkle, region * uMkA[GLITTER].w);
                    c = mix(c, c + uMkA[GLITTER].rgb * 0.2, region * 0.5);
                }

                // Brows.
                if (on(BROW_POWDER) || on(BROW_PENCIL) || on(BROW_GEL)) {
                    float brow = mask.a;
                    if (on(BROW_POWDER)) {
                        float fill = smoothstep(0.05, 0.45, brow);
                        c = paint(c, uMkA[BROW_POWDER].rgb, fill * uMkA[BROW_POWDER].w, baseLum);
                    }
                    if (on(BROW_PENCIL)) {
                        int style = int(uMkB[BROW_PENCIL].w + 0.5);
                        float lo = style == 5 ? 0.12 : style == 6 ? 0.35 : 0.22;
                        float hi = style == 1 || style == 7 ? lo + 0.08 : lo + 0.25;
                        float strokes = (style == 4) ? 0.7 + 0.3 * step(0.5, fract((q.x + q.y * 0.4) * 60.0)) : 1.0;
                        c = paint(c, uMkA[BROW_PENCIL].rgb, smoothstep(lo, hi, brow) * strokes * uMkA[BROW_PENCIL].w, baseLum);
                    }
                    if (on(BROW_GEL)) {
                        c = paint(c, uMkA[BROW_GEL].rgb, smoothstep(0.3, 0.6, brow) * 0.3, baseLum);
                        gloss = max(gloss, brow * 0.4);
                    }
                }

                // Lips.
                float lips = mask.b;
                if (lips > 0.01) {
                    float lipLum = baseLum;
                    if (on(LIP_STAIN)) c = paint(c, uMkA[LIP_STAIN].rgb, smoothstep(0.3, 0.8, lips) * uMkA[LIP_STAIN].w, lipLum);
                    if (on(LIPSTICK)) {
                        c = paint(c, uMkA[LIPSTICK].rgb, smoothstep(0.2, 0.55, lips) * clamp(uMkA[LIPSTICK].w + 0.25, 0.0, 1.0), lipLum);
                        gloss = max(gloss, uMkC[LIPSTICK].x * lips);
                        sparkle = max(sparkle, uMkC[LIPSTICK].y * lips);
                    }
                    if (on(LIP_LINER)) {
                        int style = int(uMkB[LIP_LINER].w + 0.5);
                        float edge = (style == 1) ? band(lips - 0.12, 0.1, 0.06) : band(lips - 0.32, 0.12, 0.06);
                        if (style == 2) edge = smoothstep(0.15, 0.4, lips) * (1.0 - smoothstep(0.55, 0.9, lips));
                        c = mix(c, uMkA[LIP_LINER].rgb * clamp(lipLum / 0.5, 0.6, 1.1), edge * uMkA[LIP_LINER].w);
                    }
                    if (on(LIP_GLOSS)) {
                        c = mix(c, c * 0.5 + uMkA[LIP_GLOSS].rgb * 0.5, smoothstep(0.3, 0.7, lips) * uMkA[LIP_GLOSS].w);
                        gloss = max(gloss, smoothstep(0.3, 0.7, lips));
                        sparkle = max(sparkle, uMkC[LIP_GLOSS].y * lips);
                    }
                }

                // The eyes, each in its own frame.
                vec2 el = eyeLocal(vec2(-(q.x - uEyeL.x), q.y - uEyeL.y));
                vec2 er = eyeLocal(vec2(q.x - uEyeR.x, q.y - uEyeR.y));
                if (length(el) < 0.75) c = eyeArea(c, el, baseLum, gloss, sparkle);
                else if (length(er) < 0.75) c = eyeArea(c, er, baseLum, gloss, sparkle);

                if (on(SETTING)) gloss *= 0.45;
            }

            vec3 ng = normalize(vNormal);
            if (!gl_FrontFacing) ng = -ng;
            vec3 v = normalize(uEye - vWorld);
            // The surface in detail: the scan's own normal map, and over the skin a tiled micro-relief at its real size
            // (pores ~0.15 mm, the fine cross-hatched lines between them) -- the detail a 2048 atlas cannot hold.
            mat3 tbn = cotangentFrame(ng, vWorld, vUv);
            vec4 surf = texture(uSurface, vUv);
            vec3 ns = texture(uNormalMap, vUv).xyz * 2.0 - 1.0;
            ns.y *= uNormalFlipY;
            ns.xy *= 1.0 - uToon.w;
            // The scan's normal map is tilted along the borders of its features -- brows, lips, and the ring of its
            // painted doll's eye -- baked from features shaped otherwise than the surface it lies on; lit, those
            // borders glinted as white outlines on every face. Over the features it fades out.
            if (head) {
                vec3 dq = vRest - uFaceO;
                vec3 qq = vec3(dot(dq, uFaceR), dot(dq, uFaceU), dot(dq, uFaceF)) / uIod;
                float ringL = length(eyeLocal(vec2(-(qq.x - uEyeL.x), qq.y - uEyeL.y)) / vec2(SCAN_EA, SCAN_EB));
                float ringR = length(eyeLocal(vec2(qq.x - uEyeR.x, qq.y - uEyeR.y)) / vec2(SCAN_EA, SCAN_EB));
                float feature = max(max(smoothstep(0.04, 0.3, mask.a), smoothstep(0.04, 0.3, mask.b)), 1.0 - smoothstep(1.0, 1.7, min(ringL, ringR)));
                ns.xy *= 1.0 - 0.9 * feature;
            }
            float skinW = (1.0 - mask.r) * (1.0 - eyeW) * (1.0 - vFolded);
            vec4 micro = texture(uSkinDetail, vUv * vUvScale / 0.02);
            vec2 md = (micro.xy * 2.0 - 1.0) * skinW * (head ? 1.0 : 0.7) * (1.0 - 0.7 * mask.b) * (1.0 - uToon.w);
            vec3 nDetail = normalize(tbn * normalize(vec3(ns.xy + md, max(ns.z, 0.2))));
            // Light inside skin travels a few millimetres before it leaves: diffuse light sees a blurred surface.
            vec3 nSoft = normalize(tbn * normalize(vec3(ns.xy * 0.45, 1.0)));
            float cavity = mix(1.0, micro.b, skinW);
            float ao = mix(1.0, surf.r, 0.9) * cavity;
            vec3 albedo = toLinear(c) * mix(1.0, 0.88 + 0.12 * cavity, skinW);
            vec3 L = uKeyDir;
            float sh = keyShadow(vWorld, ng);
            // Pre-integrated scattering (Penner 2011): each colour's light wraps past the terminator by how far it
            // scatters -- red furthest -- and more where the surface curves (the baked curvature); red reads the
            // blurriest normal. Shadow edges bleed red the same way.
            float curv = clamp(abs(surf.g - 0.5) * 5.0, 0.0, 1.0);
            vec3 wrap = vec3(0.36, 0.18, 0.11) * (0.6 + 0.8 * curv);
            vec3 nl = vec3(dot(normalize(mix(nSoft, ng, 0.6)), L), dot(nSoft, L), dot(nDetail, L));
            vec3 diffKey = clamp((nl + wrap) / (1.0 + wrap), 0.0, 1.0);
            diffKey *= diffKey;
            vec3 shC = vec3(pow(sh, 0.75), sh, pow(sh, 1.15));
            vec3 diffuse = KEY_COLOUR * uKeyGain * diffKey * shC + envDiffuse(nSoft) * ao;
            // Thin places (ears, nostrils, fingers) glow when light comes through them.
            float thin = (1.0 - surf.b) * skinW;
            float behind = pow(clamp(dot(v, -L) + 0.25, 0.0, 1.0), 2.0);
            // (Light has to reach the far side to come through: the shadow map gates it, and outdoors -- the sun several
            // times the studio key -- the share that passes a finger is what it is, a fraction.)
            diffuse += vec3(1.0, 0.32, 0.18) * thin * (KEY_COLOUR * uKeyGain * behind * 0.16 * mix(0.25, 1.0, sh) + envDiffuse(-ng) * 0.35);
            // Phase 12: a flush is blood under the skin -- it was mixed into c above.
            // The skin's specular: two GGX lobes (an oily sheen and a tighter one), lips glossier; the room in it,
            // dimmed where the surface is occluded (Lagarde's specular occlusion).
            float r1 = mix(0.5, 0.36, mask.b);
            float spec = (ggx(nDetail, L, v, r1, 0.028) * 0.85 + ggx(nDetail, L, v, r1 * 0.6, 0.028) * 0.15) * sh;
            float nv = max(dot(nDetail, v), 0.0);
            float fres = 0.028 + (max(1.0 - r1, 0.028) - 0.028) * pow(1.0 - nv, 5.0);
            float specOcc = clamp(pow(nv + ao, exp2(-16.0 * r1 - 1.0)) - 1.0 + ao, 0.0, 1.0);
            vec3 R = reflect(-v, nDetail);
            vec3 envSpec = envSpecular(R, r1) * fres * specOcc;
            float shine = ggx(nDetail, L, v, 0.22, 0.04) * gloss * sh;
            envSpec += envSpecular(R, 0.25) * gloss * 0.25 * specOcc;
            float rim = pow(1.0 - clamp(dot(ng, v), 0.0, 1.0), 4.0);
            float specK = 1.0 - uSpecStyle.x;
            vec3 lit = albedo * diffuse + (KEY_COLOUR * uKeyGain * (spec * 0.35 + shine * 0.6) + envSpec * 0.7) * specK + toLinear(uRimColour) * rim * 0.04;
            lit = styleLight(lit, albedo, mix(ng, nDetail, 1.0 - uToon.w), v, L, sh);
            float glint = sparkle * step(0.985, hash(floor(vRest.xy * 900.0) + floor(uTime * 3.0))) * 1.2;
            lit = mix(lit + vec3(glint), eyeLin, eyeW);
            outColour = vec4(styleFinish(toDisplay(lit)), 1.0);
        }
    """.trimIndent()

    val CLOTH_VERTEX = """
        #version 300 es
        in vec3 aPos;
        in vec3 aNormal;
        in vec2 aPat;
        in float aEdge;
        in float aArm;
        uniform mat4 uMvp;
        uniform mat4 uModel;
        uniform mat3 uNormalMatrix;
        out vec3 vNormal;
        out vec2 vPat;
        out vec3 vWorld;
        out vec3 vRest;
        out float vEdge;
        uniform float uOutline;
        $ANIMATE
        void main() {
            vec3 p = aPos;
            vec3 n = aNormal;
            vec3 t = vec3(0.0);
            animate(p, n, t, aArm);
            p += normalize(n + vec3(1e-6)) * uOutline;
            vNormal = uNormalMatrix * n;
            vPat = aPat;
            vRest = aPos;
            vEdge = aEdge;
            vWorld = (uModel * vec4(p, 1.0)).xyz;
            gl_Position = uMvp * vec4(p, 1.0);
        }
    """.trimIndent()

    val CLOTH_FRAGMENT = """
        #version 300 es
        precision highp float;
        in vec3 vNormal;
        in vec2 vPat;
        in vec3 vWorld;
        in vec3 vRest;
        in float vEdge;
        uniform vec3 uEye;
        uniform vec3 uKeyDir;
        uniform vec3 uRimColour;
        uniform float uLoose;
        // The weave: its layer in the fabric tiles, tiles per metre, specular roughness, sheen, and whether it has holes.
        uniform sampler2D uFabric;
        uniform float uWeaveLayer;
        uniform float uWeaveTiles;
        uniform float uWeaveRough;
        uniform float uWeaveSheen;
        uniform float uSeeThrough;
        const float WEAVE_LAYERS = 13.0;
        uniform vec3 uColour;
        uniform vec3 uAccent;
        uniform int uPattern;
        uniform float uScale;
        uniform float uSheen;
        out vec4 outColour;
        $LIGHT

        float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
        float noise(vec2 p) {
            vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
            return mix(mix(hash(i), hash(i + vec2(1, 0)), f.x), mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), f.x), f.y);
        }
        float fbm(vec2 p) { return noise(p) * 0.55 + noise(p * 2.1) * 0.3 + noise(p * 4.3) * 0.15; }

        // Pattern indices follow com.prism.launcher.aether.look.Pattern.
        vec3 fabric(vec2 uv, out float sheenBoost, out float sparkle) {
            sheenBoost = 0.0; sparkle = 0.0;
            vec2 p = uv * uScale;
            vec3 a = uColour; vec3 b = uAccent;
            if (uPattern == 1) return mix(a, b, step(0.5, fract(p.y * 0.5)));
            if (uPattern == 2) return mix(a, b, step(0.92, fract(p.x * 1.5)));
            if (uPattern == 3) { float g = step(0.5, fract(p.x * 0.6)) + step(0.5, fract(p.y * 0.6)); return mix(a, mix(a, b, 0.5), g * 0.5); }
            if (uPattern == 4) { float g = step(0.75, fract(p.x * 0.4)) + step(0.75, fract(p.y * 0.4)) + step(0.95, fract(p.x * 1.6)) * 0.5; return mix(a, b, clamp(g * 0.5, 0.0, 1.0)); }
            if (uPattern == 5) return mix(a, b, 1.0 - step(0.22, length(fract(p * 0.8) - 0.5)));
            if (uPattern == 6) { vec2 c = fract(p * 0.45) - 0.5; float ang = atan(c.y, c.x); float r = length(c); float petal = step(r, 0.18 + 0.08 * cos(ang * 5.0)); float centre = step(r, 0.06); return mix(mix(a, b, petal), vec3(0.95, 0.8, 0.35), centre); }
            if (uPattern == 7) { float n = fbm(p * 0.9); float spot = smoothstep(0.62, 0.66, n) - smoothstep(0.7, 0.74, n) * 0.6; return mix(a, b * 0.35, spot); }
            if (uPattern == 8) return mix(a, b, step(0.5, fract(p.x * 0.7 + sin(p.y * 0.8) * 0.6)));
            if (uPattern == 9) { float n = fbm(p * 0.35); return n < 0.4 ? a : n < 0.55 ? mix(a, b, 0.5) : n < 0.7 ? b : a * 0.6; }
            if (uPattern == 10) return mix(a, a * 0.55 + vec3(0.03, 0.05, 0.12), 0.25 + 0.25 * step(0.5, fract((p.x + p.y) * 4.0)));
            if (uPattern == 11) return a * (0.85 + 0.15 * step(0.5, fract((p.x + p.y * 0.3) * 3.0)));
            if (uPattern == 12) return a * (0.82 + 0.18 * step(0.5, fract(p.x * 3.0)));
            if (uPattern == 13) { float l = 1.0 - step(0.3, length(fract(p * 1.6) - 0.5)) * 0.35; return mix(a * 0.75, a, l); }
            if (uPattern == 14) { sheenBoost = 0.6; return a; }
            if (uPattern == 15) { sheenBoost = 0.15; return a * (0.85 + 0.2 * fbm(p * 3.0)); }
            if (uPattern == 16) { sparkle = 1.0; sheenBoost = 0.5; return a * (0.7 + 0.5 * hash(floor(p * 6.0))); }
            if (uPattern == 17) { float n = fbm(p * 0.4); return mix(a, b, 0.5 + 0.5 * sin(n * 12.0)); }
            if (uPattern == 18) { vec2 c = floor(p * 2.0); float t = mod(c.x + c.y, 2.0); vec2 f = fract(p * 2.0); float tooth = step(f.y, f.x) * t + (1.0 - t) * step(f.x, f.y); return mix(a, b, tooth); }
            if (uPattern == 19) return mix(a, b, step(0.5, fract(p.y * 0.6 + abs(fract(p.x * 0.6) - 0.5))));
            if (uPattern == 20) { float n = fbm(p * 0.6); float c2 = smoothstep(0.45, 0.5, fract(n * 5.0)); return mix(a, b, c2 * 0.7); }
            if (uPattern == 21) { vec2 r = fract(vec2(p.x + p.y, p.x - p.y) * 0.3); float d = step(r.x, 0.5) == step(r.y, 0.5) ? 1.0 : 0.0; return mix(a, b, d * 0.6 + step(0.96, fract((p.x + p.y) * 1.2)) * 0.4); }
            if (uPattern == 22) return mix(a, b, mod(floor(p.x * 0.5) + floor(p.y * 0.5), 2.0));
            if (uPattern == 23) return mix(a, b, step(0.0, uv.x));
            if (uPattern == 24) return mix(a, b, smoothstep(0.4, 1.6, uv.y));
            if (uPattern == 25) { sheenBoost = 0.85; return a; }
            if (uPattern == 26) { sheenBoost = 0.4; return a * (0.85 + 0.15 * fbm(p * 2.0)); }
            if (uPattern == 27) return a * (0.7 + 0.3 * step(0.35, length(fract(p * 3.0) - 0.5)));
            if (uPattern == 28) return a * (0.8 + 0.2 * step(0.3, length(fract(p * 1.3) - 0.5)));
            if (uPattern == 29) return a * (0.85 + 0.15 * step(0.5, fract(p.y * 2.5)));
            return a;
        }

        // One weave tile at [p] (in tiles): normal xy, cavity, coverage. Sampled with the gradients of the continuous
        // coordinate so the tile's wrap never picks a coarse mip (a seam).
        vec4 weaveAt(vec2 p) {
            vec2 f = fract(p);
            vec2 s = vec2(1.0, 1.0 / WEAVE_LAYERS);
            return textureGrad(uFabric, vec2(f.x, (uWeaveLayer + clamp(f.y, 0.004, 0.996)) / WEAVE_LAYERS), dFdx(p) * s, dFdy(p) * s);
        }

        void main() {
            if (uOutlinePass > 0.5) { outColour = vec4(styleFinish(uOutlineInk), 1.0); return; }
            float sheenBoost; float sparkle;
            vec3 base = fabric(vPat, sheenBoost, sparkle);
            vec2 wp = vPat * uWeaveTiles;
            vec4 wv = weaveAt(wp);
            // Lace, mesh and eyelet: the skin shows through the holes.
            if (uSeeThrough > 0.5 && wv.a < 0.5) discard;
            vec3 ng = normalize(vNormal);
            if (!gl_FrontFacing) ng = -ng;
            // Folds: soft creases running mostly across the body, more in loose cloth -- bent into the surface.
            vec2 w = vec2(vRest.x * 38.0 + vRest.z * 31.0, vRest.y * 9.0);
            float creaseA = noise(w + vec2(0.0, noise(w * 0.5) * 2.0));
            float creaseB = noise(w * 2.3 + 7.1);
            // (Draped garments carry their real folds in their geometry; this only adds the fine ones.)
            vec3 bend = vec3(creaseA - 0.5, (creaseB - 0.5) * 0.4, creaseB - 0.5) * (0.05 + 0.12 * uLoose) * (1.0 - uToon.w);
            vec3 nf = normalize(ng + bend);
            // The threads.
            mat3 tbn = cotangentFrame(nf, vWorld, vPat);
            vec3 nt = vec3((wv.xy * 2.0 - 1.0) * 0.75 * (1.0 - uToon.w), 0.0);
            nt.z = sqrt(max(1.0 - dot(nt.xy, nt.xy), 0.0));
            vec3 n = normalize(tbn * nt);
            // The edge: a folded hem a little lighter where it rolls, a stitch line just inside it, and the slight
            // shadow cloth throws onto skin.
            float roll = 1.0 - smoothstep(0.0, 0.18, vEdge);
            float stitch = (1.0 - smoothstep(0.0, 0.05, abs(vEdge - 0.32))) * step(0.5, fract(vPat.x * 90.0 + vPat.y * 90.0));
            base *= 1.0 + 0.06 * roll - 0.18 * stitch;
            float contact = mix(0.75, 1.0, smoothstep(0.0, 0.5, vEdge));
            float cav = wv.b;
            vec3 v = normalize(uEye - vWorld);
            vec3 L = uKeyDir;
            vec3 albedo = toLinear(base) * mix(0.6, 1.0, cav);
            float sh = keyShadow(vWorld, ng);
            float ao = cav * contact;
            float nl = dot(n, L);
            // Cloth is thin: a little light wraps through it.
            float key = clamp((nl + 0.2) / 1.2, 0.0, 1.0) * sh;
            float rough = clamp(mix(uWeaveRough, 0.3, sheenBoost * 0.6), 0.2, 0.95);
            float sheenAmt = clamp(uWeaveSheen + sheenBoost * 0.3, 0.0, 1.0);
            float nv = max(dot(n, v), 0.0);
            // Matte fibres scatter what a smooth surface would mirror: the reflection fades with roughness (wool
            // barely reflects the window; satin does).
            float smooth1 = (1.0 - rough) * (1.0 - rough);
            float fres = (0.02 + 0.5 * pow(1.0 - nv, 5.0)) * smooth1;
            vec3 diffuse = KEY_COLOUR * uKeyGain * key + envDiffuse(n) * ao;
            float spec = ggx(n, L, v, rough, 0.04) * sh * mix(0.25, 1.0, smooth1);
            vec3 envSpec = envSpecular(reflect(-v, n), rough) * fres * ao;
            // Fuzz: fibres catching the light at grazing angles, tinted by the dye.
            vec3 fuzzTint = albedo * 0.7 + 0.03;
            vec3 fuzz = (KEY_COLOUR * uKeyGain * charlie(n, L, v, 0.45) * sh + envDiffuse(n) * pow(1.0 - nv, 3.0) * 0.5 * ao) * fuzzTint * sheenAmt;
            float glint = sparkle * step(0.97, hash(floor(vPat * 400.0))) * 0.8 * sh;
            vec3 lit = albedo * diffuse + (KEY_COLOUR * uKeyGain * spec + envSpec) * (1.0 - uSpecStyle.x) + fuzz * (1.0 - uToon.w) + vec3(glint);
            lit = styleLight(lit, albedo, n, v, L, sh);
            outColour = vec4(styleFinish(toDisplay(lit)), 1.0);
        }
    """.trimIndent()

    val HAIR_VERTEX = """
        #version 300 es
        in vec3 aPos;
        in vec3 aTangent;
        in vec3 aNormal;
        in float aAlong;
        in float aSeed;
        uniform mat4 uMvp;
        uniform mat4 uModel;
        uniform mat3 uNormalMatrix;
        out vec3 vNormal;
        out vec3 vTangent;
        out vec3 vWorld;
        out float vAlong;
        out float vSeed;
        out float vSide;
        $ANIMATE
        void main() {
            vec3 p = aPos;
            vec3 n = aNormal;
            vec3 t = aTangent;
            // Each ribbon's vertices come in pairs, its left edge then its right: across the ribbon, -1 .. 1.
            vSide = (gl_VertexID % 2 == 0) ? -1.0 : 1.0;
            collideArms(p);
            animate(p, n, t, 0.0);
            vNormal = uNormalMatrix * n;
            vTangent = uNormalMatrix * t;
            vAlong = aAlong;
            vSeed = aSeed;
            vWorld = (uModel * vec4(p, 1.0)).xyz;
            gl_Position = uMvp * vec4(p, 1.0);
        }
    """.trimIndent()

    /** Kajiya-Kay strands: the highlight runs across the hair, not along it. */
    val HAIR_FRAGMENT = """
        #version 300 es
        precision highp float;
        in vec3 vNormal;
        in vec3 vTangent;
        in vec3 vWorld;
        in float vAlong;
        in float vSeed;
        in float vSide;
        uniform vec3 uEye;
        uniform vec3 uKeyDir;
        uniform vec3 uRimColour;
        uniform vec3 uHairBase;
        uniform vec3 uHairHi;
        uniform float uHairHiAmt;
        uniform vec3 uHairEnds;
        uniform float uHairEndsStart;
        uniform float uHairShine;
        out vec4 outColour;
        $LIGHT
        void main() {
            vec3 t = normalize(vTangent);
            vec3 n = normalize(vNormal);
            if (!gl_FrontFacing) n = -n;
            vec3 v = normalize(uEye - vWorld);
            // The card's layer (0 base .. 2 top) is the seed's whole part.
            float layer = floor(vSeed);
            float seed = fract(vSeed);
            vec3 colour = mix(uHairBase, uHairEnds, smoothstep(uHairEndsStart, min(1.0, uHairEndsStart + 0.35), vAlong));
            colour = mix(colour, uHairHi, step(1.0 - uHairHiAmt, seed) * step(0.001, uHairHiAmt));
            colour *= mix(0.62, 1.0, smoothstep(0.0, 0.25, vAlong)) * (0.85 + 0.3 * fract(seed * 7.13));
            // Hair beneath other hair is in its shade: the base layer darkest (it is what you glimpse between locks).
            colour *= layer < 0.5 ? 0.55 : layer < 1.5 ? 0.8 : 1.0;
            // A card is a lock of fine hairs: across it, strands about a millimetre apart (so a wide base card carries
            // many more), each its own tone and catching the light at its own angle, darker gaps between them; the
            // lock thins to its edges and its tip.
            float across = vSide * 0.5 + 0.5;
            float count = layer < 0.5 ? 30.0 : layer < 1.5 ? 20.0 : 13.0;
            float strand = floor(across * count);
            float sr = fract(sin(dot(vec2(strand, floor(seed * 997.0)), vec2(12.9898, 78.233))) * 43758.5453);
            float gap = smoothstep(0.0, 0.35, 1.0 - abs(fract(across * count) - 0.5) * 2.0);
            colour *= (0.72 + 0.36 * sr) * mix(0.7, 1.0, gap);
            float alpha = (1.0 - smoothstep(0.7, 1.0, abs(vSide))) * (1.0 - smoothstep(0.82, 1.0, vAlong) * 0.85);
            float tl = dot(t, uKeyDir);
            float diffuse = mix(0.35, 1.0, sqrt(max(0.0, 1.0 - tl * tl))) * (0.55 + 0.45 * max(dot(n, uKeyDir), 0.0));
            vec3 h = normalize(uKeyDir + v);
            float th = dot(t, h) + (sr - 0.5) * 0.12;
            float spec = pow(sqrt(max(0.0, 1.0 - th * th)), 90.0) * uHairShine * 0.45;
            float spec2 = pow(sqrt(max(0.0, 1.0 - (th + 0.12) * (th + 0.12))), 24.0) * uHairShine * 0.2;
            float rim = pow(1.0 - clamp(abs(dot(n, v)), 0.0, 1.0), 3.0);
            float sh = keyShadow(vWorld, n);
            vec3 lin = toLinear(colour);
            // Light scattered through a lock: the room behind it shows through its thin edges.
            vec3 room = envDiffuse(n) * mix(0.55, 1.0, gap);
            vec3 key = KEY_COLOUR * uKeyGain * sh;
            vec3 lit = lin * diffuse * key * 0.55 + lin * room * 0.8 + key * spec * 0.35 * gap + lin * spec2 * key * 0.6
                     + envSpecular(reflect(-v, n), 0.45) * 0.08 * gap + toLinear(uRimColour) * rim * 0.04;
            if (uToon.x > 0.5) {
                // Banded hair: flat tones, and the "angel ring" -- one hard band of highlight across the lock.
                lit = styleLight(lit, lin, n, v, uKeyDir, sh) + KEY_COLOUR * uKeyGain * smoothstep(0.86, 0.9, sqrt(max(0.0, 1.0 - th * th))) * uToon.z * 0.25;
            } else lit = styleLight(lit, lin, n, v, uKeyDir, sh);
            // Alpha becomes coverage (multisampled): soft, thinning edges without sorting thousands of strands.
            outColour = vec4(styleFinish(toDisplay(lit)), alpha);
        }
    """.trimIndent()

    /**
     * The city round her (CityGen, modules modelled in Blender): instanced, physically based. Each vertex is a module's
     * (position, normal, uv, material) placed by its instance (position, turn about y, scale, a random); the material
     * table says how each surface is shaded -- a scanned texture set mapped tri-planar at real scale with its normal and
     * roughness, or a flat colour -- and what kind it is (glass, leaves, a lamp, a room's ceiling light, car lights).
     * The ground mesh goes through the same program with a neutral instance.
     */
    val CITY_VERTEX = """
        #version 300 es
        in vec3 aPos;
        in vec3 aNormal;
        in vec2 aUv;
        in float aMat;
        in vec4 iA;          // instance position (city space), turn about y
        in vec4 iB;          // instance scale, random
        uniform mat4 uMvp;
        uniform mat4 uModel;
        uniform mat3 uNormalMatrix;
        out vec3 vWorld;
        out vec3 vCity;
        out vec3 vNormal;
        out vec3 vCityNormal;
        out vec2 vUv;
        out float vMat;
        out float vRnd;
        out vec3 vCanopy;
        void main() {
            float c = cos(iA.w), s = sin(iA.w);
            vec3 p = aPos * iB.xyz;
            vec3 q = vec3(c * p.x + s * p.z, p.y, -s * p.x + c * p.z) + iA.xyz;
            vec3 n = aNormal / max(iB.xyz, vec3(1e-3));
            vec3 cn = normalize(vec3(c * n.x + s * n.z, n.y, -s * n.x + c * n.z));
            vCity = q;
            vCityNormal = cn;
            vWorld = (uModel * vec4(q, 1.0)).xyz;
            vNormal = uNormalMatrix * cn;
            vUv = aUv;
            vMat = aMat;
            vRnd = iB.w;
            // Where this point sits in a street tree's crown (centre 4.4 m up, 2.1 x 1.3 x 2.1 m half-axes): 0 the
            // middle, 1 the outside -- for the crown's own shade (its outer leaves shadow the ones within).
            vCanopy = (q - iA.xyz - vec3(0.0, 4.4 * iB.y, 0.0)) / (vec3(2.1, 1.3, 2.1) * iB.xyz);
            gl_Position = uMvp * vec4(q, 1.0);
        }
    """.trimIndent()

    /** The city's surfaces. */
    val CITY_FRAGMENT = """
        #version 300 es
        precision highp float;
        precision highp sampler2DArray;
        in vec3 vWorld;
        in vec3 vCity;
        in vec3 vNormal;
        in vec3 vCityNormal;
        in vec2 vUv;
        in float vMat;
        in float vRnd;
        in vec3 vCanopy;
        uniform vec3 uEye;
        uniform vec3 uKeyDir;
        uniform mat4 uModel;
        uniform sampler2DArray uCityColour;
        uniform sampler2DArray uCityNormal;
        uniform vec4 uMatA[48];     // tint rgb, texture layer (-1 flat)
        uniform vec4 uMatB[48];     // metres per tile, roughness, metal, kind
        uniform float uFog;
        uniform float uNight;
        uniform float uGlassPass;
        out vec4 outColour;
        $LIGHT
        float h12(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
        float vnoise(vec2 p) {
            vec2 i = floor(p), f = fract(p); f = f * f * (3.0 - 2.0 * f);
            return mix(mix(h12(i), h12(i + vec2(1, 0)), f.x), mix(h12(i + vec2(0, 1)), h12(i + vec2(1, 1)), f.x), f.y);
        }

        // Tri-planar: the scanned set projected along each axis at its real size, blended by the surface's facing.
        vec4 tri(sampler2DArray t, vec3 p, vec3 n, float scale, float layer) {
            vec3 w = pow(abs(n), vec3(4.0)); w /= dot(w, vec3(1.0));
            return texture(t, vec3(p.zy / scale, layer)) * w.x + texture(t, vec3(p.xz / scale, layer)) * w.y + texture(t, vec3(p.xy / scale, layer)) * w.z;
        }
        vec3 triNormal(vec3 p, vec3 n, float scale, float layer, out float rough) {
            vec3 w = pow(abs(n), vec3(4.0)); w /= dot(w, vec3(1.0));
            vec4 tx = texture(uCityNormal, vec3(p.zy / scale, layer));
            vec4 ty = texture(uCityNormal, vec3(p.xz / scale, layer));
            vec4 tz = texture(uCityNormal, vec3(p.xy / scale, layer));
            rough = tx.b * w.x + ty.b * w.y + tz.b * w.z;
            // Whiteout blend (Golus): each plane's tangent normal swizzled into world axes, weighted by facing.
            vec2 nx = tx.xy * 2.0 - 1.0, ny = ty.xy * 2.0 - 1.0, nz = tz.xy * 2.0 - 1.0;
            vec3 a = vec3(nx + n.zy, sqrt(max(1.0 - dot(nx, nx), 0.0)) * n.x);
            vec3 b = vec3(ny + n.xz, sqrt(max(1.0 - dot(ny, ny), 0.0)) * n.y);
            vec3 c = vec3(nz + n.xy, sqrt(max(1.0 - dot(nz, nz), 0.0)) * n.z);
            return normalize(a.zyx * w.x + b.xzy * w.y + c.xyz * w.z);
        }

        void main() {
            int m = int(vMat + 0.5);
            vec4 A = uMatA[m]; vec4 B = uMatB[m];
            int kind = int(B.w + 0.5);
            bool glass = kind == 1;
            if (glass != (uGlassPass > 0.5)) discard;
            vec3 nGeo = normalize(vCityNormal);
            if (!gl_FrontFacing) nGeo = -nGeo;
            vec3 albedo = A.rgb;
            float rough = B.y;
            vec3 n = nGeo;
            if (A.w >= 0.0) {
                vec3 tex = tri(uCityColour, vCity, nGeo, B.x, A.w).rgb;
                // A touch of per-instance variation, so a thousand identical bays are a thousand stones.
                albedo = toLinear(tex) * A.rgb * (0.9 + 0.2 * vRnd);
                float r;
                n = triNormal(vCity, nGeo, B.x, A.w, r);
                rough = clamp(r * B.y / 0.8, 0.05, 1.0);
                // Grime: the first metre of walls, and soot streaks running down.
                float dirt = (1.0 - smoothstep(0.0, 1.4, vCity.y - 0.15)) * 0.35 * (1.0 - abs(nGeo.y));
                float streak = smoothstep(0.62, 0.85, h12(floor(vec2(vCity.x + vCity.z, vCity.y * 0.08) * vec2(6.0, 1.0)))) * 0.25 * (1.0 - abs(nGeo.y));
                albedo *= 1.0 - dirt - streak;
            } else albedo = toLinear(albedo);
            if (m == 21) {
                // Canvas (awnings, sidewalk sheds): one dyed colour per instance, a woven texture, matte.
                vec3 dyes[6] = vec3[6](vec3(0.08, 0.2, 0.12), vec3(0.04), vec3(0.05, 0.07, 0.15), vec3(0.22, 0.05, 0.06), vec3(0.11, 0.11, 0.1), vec3(0.42, 0.36, 0.26));
                albedo = toLinear(dyes[int(vRnd * 5.99)]);
                float fw = max(fwidth(vCity.x + vCity.z) * 300.0, 1.0);
                albedo *= 0.9 + 0.1 * (sin((vCity.x + vCity.z) * 300.0) * sin(vCity.y * 300.0)) / fw;
                albedo *= 0.85 + 0.3 * vnoise(vCity.xy * 1.7 + vCity.zz);
                rough = 0.85;
            }
            if (m == 27) {
                // Bark: vertical fissures and plates (no scan for it), as a bump and a mottle.
                vec2 bp = vec2((vCity.x + vCity.z) * 28.0, vCity.y * 5.0);
                float b0 = vnoise(bp), bx = vnoise(bp + vec2(0.3, 0.0)), by = vnoise(bp + vec2(0.0, 0.3));
                n = normalize(n + vec3((b0 - bx) * 2.4, (b0 - by) * 0.6, (b0 - bx) * 2.4) * (1.0 - abs(nGeo.y)));
                albedo *= 0.55 + 0.75 * vnoise(bp * 0.5 + 7.0);
            }
            if (kind == 8) {
                // Car paint: one colour per car.
                vec3 hues[6] = vec3[6](vec3(0.03), vec3(0.55), vec3(0.18, 0.02, 0.02), vec3(0.02, 0.05, 0.15), vec3(0.75, 0.74, 0.72), vec3(0.06, 0.09, 0.08));
                albedo = toLinear(hues[int(vRnd * 5.99)]);
            }
            if (kind == 2) {
                // Leaves: each card a spray of leaves (alpha cut), lighter where the light comes through.
                // Each leaf: an ellipse two and a half times as long as it is wide, pointed at both ends, turned its own way.
                vec2 g = vUv * 4.6;
                vec2 cell = floor(g); float best = 9.0; float id = 0.0;
                for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                    vec2 c = cell + vec2(float(i), float(j));
                    vec2 o = vec2(h12(c), h12(c + 17.3));
                    float ang = h12(c + 5.7) * 6.2831853;
                    vec2 q = g - c - o;
                    q = vec2(cos(ang) * q.x + sin(ang) * q.y, -sin(ang) * q.x + cos(ang) * q.y);
                    float w = 0.17 * (1.0 - pow(clamp(abs(q.x) / 0.42, 0.0, 1.0), 1.6));
                    float dd = abs(q.y) / max(w, 1e-3);
                    if (abs(q.x) < 0.42 && dd < best) { best = dd; id = h12(c + 3.1); }
                }
                if (best > 1.0 || length(vUv - 0.5) > 0.5) discard;
                albedo *= (0.55 + 0.7 * id) * mix(0.75, 1.0, best);
            }
            vec3 v = normalize(uEye - vWorld);
            vec3 nw = normalize(mat3(uModel) * n);
            vec3 gw = normalize(mat3(uModel) * nGeo);
            vec3 L = uKeyDir;
            float sh = keyShadow(vWorld, gw);
            float day = 1.0 - 0.85 * uNight;
            float ndl = max(dot(nw, L), 0.0);
            if (kind == 2) ndl = max(ndl, 0.6 * max(dot(-nw, L), 0.0));
            // A crown shades itself: leaves inside it and on its far side from the sun get little of either light.
            float crownAo = 1.0;
            if (kind == 2 || m == 27) {
                float r = length(vCanopy);
                if (r < 1.6) {
                    vec3 Lc = normalize(transpose(mat3(uModel)) * L);
                    float facing = dot(normalize(vCanopy + vec3(0.0, 0.25, 0.0)), Lc);
                    crownAo = mix(0.45, 1.0, smoothstep(0.1, 1.0, r));
                    ndl *= mix(0.22, 1.0, smoothstep(-0.5, 0.6, facing)) * mix(0.45, 1.0, smoothstep(0.3, 1.0, r));
                }
            }
            vec3 F0 = mix(vec3(0.04), albedo, B.z);
            // The street's own bounce: sunlit pavement and facades light what is in shade (most of a canyon's shade
            // light; the sky alone leaves it too dark and too blue). Strongest on walls and undersides, warm.
            vec3 bounce = KEY_COLOUR * vec3(1.0, 0.95, 0.88) * uKeyGain * 0.085 * (1.0 - 0.6 * max(nw.y, 0.0)) * day;
            vec3 diffuse = albedo * (1.0 - B.z) * (KEY_COLOUR * uKeyGain * ndl * sh * day + (envDiffuse(nw) + bounce) * crownAo);
            vec3 R = reflect(-v, nw);
            float nv = max(dot(nw, v), 0.0);
            vec3 fres = F0 + (1.0 - F0) * pow(1.0 - nv, 5.0) * (1.0 - rough);
            vec3 spec = KEY_COLOUR * uKeyGain * ggx(nw, L, v, rough, F0.g) * sh * day + envSpecular(R, clamp(rough, 0.25, 0.7)) * fres;
            vec3 lit = diffuse + spec * (1.0 - uSpecStyle.x);
            // Lights: lamps and car lights come on at dusk; a room's ceiling light in about two rooms in three.
            if (kind == 3) lit += toLinear(A.rgb) * mix(0.0, 30.0, uNight);
            else if (kind == 4) lit += roomLight(vRnd, 3.0, uNight) * mix(0.2, 6.0, uNight);
            else if (kind == 5) lit += toLinear(A.rgb) * mix(0.4, 10.0, uNight);
            else if (kind == 6) lit += toLinear(A.rgb) * mix(0.4, 5.0, uNight);
            else if (kind == 7) lit += toLinear(A.rgb) * 4.0;
            // A room's walls, floor and desk are indoors: no sun, a few per cent of the sky through the window, and its
            // ceiling light when on. By day that is a hundredth of the street's light, so windows read dark, as they
            // do in every photograph of a street (the glass's reflection carries them); at dusk the rooms glow.
            else if (kind == 9) lit = albedo * (envDiffuse(nw) * 0.035 * day + roomLight(vRnd, mod(vCity.y - 0.15, 3.66), uNight) * mix(0.1, 3.2, uNight));
            lit = styleLight(lit, albedo, nw, v, L, sh * day);
            float alpha = 1.0;
            if (glass) {
                // Glass over the room behind it: its reflection, the more at grazing angles; mostly see-through head-on.
                float f = 0.04 + 0.96 * pow(1.0 - nv, 5.0);
                lit = envSpecular(R, 0.25) * 0.55 + KEY_COLOUR * uKeyGain * ggx(nw, L, v, 0.05, 0.04) * sh * day;
                lit = mix(lit * 0.2 + albedo * 0.02, lit, f);
                alpha = mix(0.18, 0.85, f);
            }
            // Distance: the air between her and the far blocks takes the sky's own colour at the horizon.
            float dist = length(vWorld - uEye);
            float fog = 1.0 - exp(-dist * uFog);
            lit = mix(lit, envSpecular(normalize(vec3(-v.x, 0.06, -v.z)), 0.7), fog);
            outColour = vec4(styleFinish(toDisplay(lit)), alpha);
        }
    """.trimIndent()

    /**
     * Facades beyond the detailed geometry's reach: one quad per bay, painted from the bay's description (its wall's
     * scanned texture, its window -- sash, curtain wall or shopfront -- with the sky in the glass and, at dusk, a lit
     * room behind one window in two). At 150 m and more a bay is a few pixels; this is what it looks like there.
     */
    val CITY_FAR_VERTEX = """
        #version 300 es
        in vec2 aCorner;     // 0..1 across the quad
        in vec4 iA;
        in vec4 iB;
        in float iModule;
        uniform mat4 uMvp;
        uniform mat4 uModel;
        uniform vec4 uFarA[32];   // width, height, window x0, x1
        uniform vec4 uFarB[32];   // window z0, z1, wall material, glass kind
        out vec3 vWorld;
        out vec3 vCity;
        out vec3 vNormal;
        out vec2 vLocal;
        flat out int vModule;
        out float vRnd;
        void main() {
            int m = int(iModule + 0.5);
            vec4 fa = uFarA[m];
            vec2 local = aCorner * fa.xy;
            vec3 p = vec3(local.x, local.y, 0.0) * iB.xyz;
            float c = cos(iA.w), s = sin(iA.w);
            vec3 q = vec3(c * p.x + s * p.z, p.y, -s * p.x + c * p.z) + iA.xyz;
            vCity = q;
            vNormal = vec3(s, 0.0, c);
            vWorld = (uModel * vec4(q, 1.0)).xyz;
            vLocal = local;
            vModule = m;
            vRnd = iB.w;
            gl_Position = uMvp * vec4(q, 1.0);
        }
    """.trimIndent()

    val CITY_FAR_FRAGMENT = """
        #version 300 es
        precision highp float;
        precision highp sampler2DArray;
        in vec3 vWorld;
        in vec3 vCity;
        in vec3 vNormal;
        in vec2 vLocal;
        flat in int vModule;
        in float vRnd;
        uniform vec3 uEye;
        uniform vec3 uKeyDir;
        uniform mat4 uModel;
        uniform sampler2DArray uCityColour;
        uniform vec4 uMatA[48];
        uniform vec4 uMatB[48];
        uniform vec4 uFarA[32];
        uniform vec4 uFarB[32];
        uniform float uFog;
        uniform float uNight;
        out vec4 outColour;
        $LIGHT
        void main() {
            vec4 fa = uFarA[vModule]; vec4 fb = uFarB[vModule];
            int wm = int(fb.z + 0.5);
            vec4 A = uMatA[wm]; vec4 B = uMatB[wm];
            vec3 nw = normalize(mat3(uModel) * vNormal);
            vec3 v = normalize(uEye - vWorld);
            vec3 albedo = A.w >= 0.0 ? toLinear(texture(uCityColour, vec3((vCity.xy + vCity.zy) / B.x, A.w)).rgb) * A.rgb * (0.9 + 0.2 * vRnd) : toLinear(A.rgb);
            bool win = fa.z >= 0.0 && vLocal.x > fa.z && vLocal.x < fa.w && vLocal.y > fb.x && vLocal.y < fb.y;
            float sh = keyShadow(vWorld, nw);
            float day = 1.0 - 0.85 * uNight;
            vec3 lit;
            if (win) {
                // The window: the sky in the glass, the room's darkness or its light behind.
                float nv = max(dot(nw, v), 0.0);
                float f = 0.04 + 0.96 * pow(1.0 - nv, 5.0);
                vec3 room = toLinear(vec3(0.05, 0.045, 0.04)) * 0.15 + roomLight(vRnd, 0.4 + 2.6 * (vLocal.y - fb.x) / max(fb.y - fb.x, 1e-3), uNight) * mix(0.05, 2.4, uNight);
                lit = mix(room, envSpecular(reflect(-v, nw), 0.25) * 0.5, mix(0.3, 1.0, f));
                // A frame line round it.
                float edge = min(min(vLocal.x - fa.z, fa.w - vLocal.x), min(vLocal.y - fb.x, fb.y - vLocal.y));
                lit = mix(lit * 0.2, lit, smoothstep(0.03, 0.07, edge));
            } else {
                // The wall: lit, with the reveal's shadow under each window's head.
                vec3 bounce = KEY_COLOUR * vec3(1.0, 0.95, 0.88) * uKeyGain * 0.085 * day;
                lit = albedo * (KEY_COLOUR * uKeyGain * max(dot(nw, uKeyDir), 0.0) * sh * day + envDiffuse(nw) + bounce);
                if (fa.z >= 0.0) lit *= 1.0 - 0.35 * step(fa.z - 0.15, vLocal.x) * step(vLocal.x, fa.w + 0.15) * smoothstep(fb.y + 0.3, fb.y, vLocal.y) * step(fb.y, vLocal.y);
            }
            lit = styleLight(lit, albedo, nw, v, uKeyDir, sh * day);
            float fog = 1.0 - exp(-length(vWorld - uEye) * uFog);
            lit = mix(lit, envSpecular(normalize(vec3(-v.x, 0.06, -v.z)), 0.7), fog);
            outColour = vec4(styleFinish(toDisplay(lit)), 1.0);
        }
    """.trimIndent()

    /** Depth only, for the city's shadows: the same instancing. */
    val CITY_SHADOW_VERTEX = """
        #version 300 es
        in vec3 aPos;
        in vec4 iA;
        in vec4 iB;
        uniform mat4 uMvp;
        void main() {
            float c = cos(iA.w), s = sin(iA.w);
            vec3 p = aPos * iB.xyz;
            gl_Position = uMvp * vec4(vec3(c * p.x + s * p.z, p.y, -s * p.x + c * p.z) + iA.xyz, 1.0);
        }
    """.trimIndent()

    /** The sky behind the city: the style's gradient, the sun's glow, stars at night. */
    val SKY_VERTEX = """
        #version 300 es
        out vec2 vNdc;
        void main() {
            vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
            vNdc = p * 2.0 - 1.0;
            gl_Position = vec4(vNdc, 1.0, 1.0);
        }
    """.trimIndent()

    val SKY_FRAGMENT = """
        #version 300 es
        precision highp float;
        in vec2 vNdc;
        uniform mat4 uInvViewProj;
        uniform vec3 uKeyDir;
        uniform vec3 uSkyTop;
        uniform vec3 uSkyHorizon;
        uniform float uNight;
        uniform vec3 uEye;
        uniform sampler2D uSkyTex;
        uniform float uSkyTexOn;
        uniform float uSkyCrop;
        out vec4 outColour;
        $LIGHT
        void main() {
            vec4 far = uInvViewProj * vec4(vNdc, 1.0, 1.0);
            vec3 d = normalize(far.xyz / far.w - uEye);
            float up = clamp(d.y, -0.1, 1.0);
            vec3 c = mix(toLinear(uSkyHorizon), toLinear(uSkyTop), pow(clamp(up, 0.0, 1.0), 0.55));
            if (uSkyTexOn > 0.5) {
                // The photographed sky (the same one that lights her and the city), in the environment's layout.
                vec3 e = normalize(envDir(d));
                vec2 uv = vec2(0.5 + atan(e.x, -e.z) / 6.2831853, 0.5 - asin(clamp(e.y, -1.0, 1.0)) / 3.1415927);
                // The 8K sky stores only its upper part (zenith to a little below the horizon): uSkyCrop of the full v.
                if (uSkyCrop > 0.0) uv.y = min(uv.y / uSkyCrop, 1.0);
                outColour = vec4(styleFinish(toDisplay(rgbm(textureLod(uSkyTex, uv, 0.0)) * uEnvGain)), 1.0);
                return;
            }
            float sun = max(dot(d, normalize(uKeyDir)), 0.0);
            c += KEY_COLOUR * (pow(sun, 64.0) * 3.0 + pow(sun, 6.0) * 0.25) * (1.0 - uNight);
            vec2 sp = floor(vec2(atan(d.z, d.x), d.y) * 300.0);
            c += vec3(step(0.997, fract(sin(dot(sp, vec2(12.9898, 78.233))) * 43758.5453))) * uNight * smoothstep(0.05, 0.3, up);
            outColour = vec4(styleFinish(toDisplay(c * 1.6)), 1.0);
        }
    """.trimIndent()

    /** Depth only, for the sun's shadow map: every program's vertex shader runs with the light's matrix. */
    val SHADOW_FRAGMENT = """
        #version 300 es
        precision mediump float;
        void main() {}
    """.trimIndent()

}
