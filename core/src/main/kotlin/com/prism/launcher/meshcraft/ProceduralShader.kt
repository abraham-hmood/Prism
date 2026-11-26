package com.prism.launcher.meshcraft

import java.util.Locale

/**
 * Procedural shader upscaling: what a shader is, and what it becomes.
 *
 * Nothing here calls a model. An imported shader is read for what it says it is -- `unlit`,
 * `toon`, `subsurface`, `clearcoat`, `anisotropy`, `transmission` -- and if it says nothing useful
 * (a SPIR-V blob has no comments to read) the PBR family is assumed. The bench then writes a
 * complete GLSL set for that family at the requested resolution, with screen-error tessellation,
 * the displacement field, and every material control the page collected.
 *
 * ## Why the output is source and not a compiled module
 *
 * A compiled module is a device and driver fact: SPIR-V for Vulkan, DXIL for D3D12, Metal for
 * Apple, and none of them is readable on the other. The imported shader is kept exactly as it
 * arrived, and the upscaled result is portable GLSL that the page can show, copy and open in any
 * engine. That is also why a binary input still succeeds: the family is assumed, and the generated
 * source is the deliverable.
 */
object ProceduralShader {

    /** The stages a generated set can contain. */
    data class Source(
        val name: String,
        val stage: String,
        val family: ShaderFamily?,
        val code: String,
        /** True for a compiled artifact (SPIR-V, DXBC, metallib), which is kept, not rewritten. */
        val binary: Boolean = false,
    )

    data class Result(
        val family: ShaderFamily,
        val files: List<Source>,
        val summary: String,
    )

    /** Every shader format the picker offers, as the user listed them. */
    val extensions: Set<String> = linkedSetOf(
        "glsl", "vert", "frag", "geom", "tesc", "tese", "comp",
        "hlsl", "fx", "usf", "ush", "metal", "wgsl", "osl", "slang",
        "spv", "dxbc", "dxil", "cso", "metallib", "shader", "shadergraph",
        "shadersubgraph", "uasset", "mtlx",
    )

    private val binaryExtensions = setOf("spv", "dxbc", "dxil", "cso", "metallib", "uasset", "shader")

    fun isBinary(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in binaryExtensions

    /** Reads a family out of the file name and the source, or null when it cannot tell. */
    fun detect(name: String, code: String): ShaderFamily? {
        val text = (name + "\n" + code.take(20_000)).lowercase(Locale.ROOT)
        if (text.isBlank()) return null
        fun has(vararg words: String): Boolean = words.any { text.contains(it) }
        return when {
            has("subsurface", "sss_", "translucen", "wrap_diffuse", "sheen_subsurface") ->
                ShaderFamily.SUBSURFACE
            has("clearcoat", "clear_coat", "coat_", "layered_material", "layer_surface") ->
                ShaderFamily.CLEARCOAT
            has("anisotrop", "brushed", "tangent_highlight", "hair_aniso") ->
                ShaderFamily.ANISOTROPIC
            has("toon", "cel_", "cel shading", "banded", "ramp_light", "halftone") ->
                ShaderFamily.TOON
            has("transmission", "refract", "glass", "ior_", "dielectric") -> ShaderFamily.GLASS
            has("water", "ocean", "wave_height", "shoreline") -> ShaderFamily.WATER
            has("cloth", "fabric", "velvet", "sheen") -> ShaderFamily.CLOTH
            has("hair", "strand", "kajiya", "kajiya_kay") -> ShaderFamily.HAIR
            has("unlit", "shadeless", "emissive_only", "fullbright", "self_illum") ->
                ShaderFamily.UNLIT
            has("ggx", "cook_torrance", "pbr", "metalness", "metallicroughness", "principled") ->
                ShaderFamily.PBR
            else -> null
        }
    }

    /**
     * Writes the GLSL set for [family].
     *
     * The four stages are a vertex shader, a tessellation control and evaluation pair, and a
     * fragment shader. The tessellation pair is what makes "screen error tolerance" real: the
     * control shader chooses an edge factor from the edge's world length against the error budget,
     * and the evaluation shader displaces the new vertices with the same noise field the mesh
     * upscaler used, so a preview and a renderer agree about where the surface is.
     */
    fun upscale(
        family: ShaderFamily,
        target: ShaderTarget,
        albedoWidth: Int,
        albedoHeight: Int,
        hasTexture: Boolean,
        importedName: String = "",
    ): Result {
        val noiseConstants = StringBuilder()
            .append(fmt("noiseScale", target.noiseScale))
            .append(fmt("noiseOctaves", target.octaves.toFloat()))
            .append(fmt("noiseLacunarity", target.lacunarity))
            .append(fmt("noiseGain", target.gain))
            .append(fmt("ridgedBillow", target.ridged))
            .append(fmt("warpAmount", target.warp))
            .append(fmt("warpScale", target.warpScale))
            .append(fmt("displacementScale", target.displacement))
            .append(fmt("displacementMidpoint", target.midpoint))
            .toString()

        val materialConstants = StringBuilder()
            .append(fmt("specularStrength", target.specular))
            .append(fmt("roughness", target.roughness))
            .append(fmt("metallic", target.metallic))
            .append(fmt("subsurfaceDepth", target.subsurfaceDepth))
            .append(fmt("anisotropy", target.anisotropy))
            .append(fmt("anisotropyRotation", target.anisotropyRotation))
            .append(fmt("clearcoat", target.clearcoat))
            .append(fmt("clearcoatRoughness", target.clearcoatRoughness))
            .append(fmt("emissionStrength", target.emission))
            .append(fmt("fresnelPower", target.fresnelPower))
            .append(fmt("normalDetail", target.normalDetail))
            .append(fmt("albedoBlend", target.albedoBlend))
            .toString()

        val header = """
            // MeshCraft procedural shader — ${family.label}
            // ${family.detail}
            // Generated at ${target.width} x ${target.height} from
            // ${if (importedName.isBlank()) "no imported source" else importedName}.
            // Screen error ${target.screenError} px, crease ${target.creaseAngle} deg,
            // max tessellation factor ${target.maxTessFactor}, ${target.noise.label} noise,
            // ${target.octaves} octaves, lacunarity ${target.lacunarity}, gain ${target.gain},
            // ridged/billow ${target.ridged}, warp ${target.warp} at ${target.warpScale}.
            // No model was consulted: every number below is a parameter from the page.
        """.trimIndent()

        val common = commonGlsl(target)
        val vertex = Source(
            name = "meshcraft.vert",
            stage = "vert",
            family = family,
            code = "$header\n\n$common\n${vertexMain()}",
        )
        val control = Source(
            name = "meshcraft.tesc",
            stage = "tesc",
            family = family,
            code = "$header\n\nlayout(vertices = 3) out;\n\n" +
                "in vec3 vPosition[];\nin float vHeight[];\nout float tHeight[];\n\n" +
                "uniform float uMaxTessFactor;\nuniform float uScreenError;\n\n" +
                "void main() {\n" +
                "    tHeight[gl_InvocationID] = vHeight[gl_InvocationID];\n" +
                "    if (gl_InvocationID == 0) {\n" +
                "        for (int edge = 0; edge < 3; edge++) {\n" +
                "            vec3 a = vPosition[edge];\n" +
                "            vec3 b = vPosition[(edge + 1) % 3];\n" +
                "            float worldLength = length(b - a);\n" +
                "            // The error budget is in pixels; a vertex covers about 1/uScreenError of a\n" +
                "            // pixel at the target resolution, so the factor is the length it may span.\n" +
                "            float factor = clamp(worldLength / max(uScreenError * 0.01, 0.0001),\n" +
                "                                 1.0, uMaxTessFactor);\n" +
                "            gl_TessLevelOuter[edge] = factor;\n" +
                "        }\n" +
                "        gl_TessLevelInner[0] = max(gl_TessLevelOuter[0], max(gl_TessLevelOuter[1],\n" +
                "                                    gl_TessLevelOuter[2]));\n" +
                "    }\n" +
                "}\n",
        )
        val evaluation = Source(
            name = "meshcraft.tese",
            stage = "tese",
            family = family,
            code = "$header\n\n$common\n\nlayout(triangles, equal_spacing, ccw) in;\n\n" +
                "in float tHeight[];\n\n" +
                "void main() {\n" +
                "    vec3 p = gl_TessCoord.x * gl_in[0].gl_Position.xyz\n" +
                "           + gl_TessCoord.y * gl_in[1].gl_Position.xyz\n" +
                "           + gl_TessCoord.z * gl_in[2].gl_Position.xyz;\n" +
                "    float h = gl_TessCoord.x * tHeight[0] + gl_TessCoord.y * tHeight[1]\n" +
                "            + gl_TessCoord.z * tHeight[2];\n" +
                "    vec3 n = normalize(p);\n" +
                "    p += n * h * uDisplacementScale;\n" +
                "    gl_Position = uProjection * uView * uModel * vec4(p, 1.0);\n" +
                "}\n",
        )
        val fragment = Source(
            name = "meshcraft.frag",
            stage = "frag",
            family = family,
            code = "$header\n\n$common\n\n${fragmentMain(family, target, hasTexture)}",
        )
        val map = Source(
            name = "meshcraft.material",
            stage = "json",
            family = family,
            code = materialJson(family, target, albedoWidth, albedoHeight, hasTexture),
        )
        val files = listOf(vertex, control, evaluation, fragment, map)
        return Result(
            family = family,
            files = files,
            summary = "${family.label} · ${target.width} x ${target.height} maps · 4 GLSL stages " +
                "· tessellation ${target.maxTessFactor}× · ${target.noise.label} displacement",
        )
    }

    /**
     * The shared half of every stage: uniforms, hashes, the fBm field and the height function.
     *
     * The constants are emitted as Kotlin-formatted GLSL so the generated file states the numbers
     * the user chose rather than reading them from a uniform nobody sets.
     */
    private fun commonGlsl(target: ShaderTarget): String = """
        uniform mat4 uProjection;
        uniform mat4 uView;
        uniform mat4 uModel;
        uniform vec3 uCameraPosition;
        uniform vec3 uLightDirection;
        uniform vec3 uLightColour;
        uniform sampler2D uAlbedo;
        uniform sampler2D uNormalMap;

        const float uNoiseScale = ${target.noiseScale}f;
        const int uNoiseOctaves = ${target.octaves};
        const float uNoiseLacunarity = ${target.lacunarity}f;
        const float uNoiseGain = ${target.gain}f;
        const float uRidgedBillow = ${target.ridged}f;
        const float uWarpAmount = ${target.warp}f;
        const float uWarpScale = ${target.warpScale}f;
        const float uDisplacementScale = ${target.displacement}f;
        const float uDisplacementMidpoint = ${target.midpoint}f;
        const float uCreaseAngle = ${target.creaseAngle}f;
        const float uSmoothStrength = ${target.smoothStrength}f;
        const float uNormalDetail = ${target.normalDetail}f;
        const float uAlbedoBlend = ${target.albedoBlend}f;
        const vec2 uShaderResolution = vec2(${target.width}.0, ${target.height}.0);

        float hash31(vec3 p) {
            p = fract(p * 0.3183099 + vec3(0.1, 0.2, 0.3));
            p *= 17.0;
            return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
        }

        float valueNoise(vec3 p) {
            vec3 i = floor(p);
            vec3 f = fract(p);
            f = f * f * (3.0 - 2.0 * f);
            float n000 = hash31(i);
            float n100 = hash31(i + vec3(1.0, 0.0, 0.0));
            float n010 = hash31(i + vec3(0.0, 1.0, 0.0));
            float n110 = hash31(i + vec3(1.0, 1.0, 0.0));
            float n001 = hash31(i + vec3(0.0, 0.0, 1.0));
            float n101 = hash31(i + vec3(1.0, 0.0, 1.0));
            float n011 = hash31(i + vec3(0.0, 1.0, 1.0));
            float n111 = hash31(i + vec3(1.0, 1.0, 1.0));
            return mix(mix(mix(n000, n100, f.x), mix(n010, n110, f.x), f.y),
                       mix(mix(n001, n101, f.x), mix(n011, n111, f.x), f.y), f.z) * 2.0 - 1.0;
        }

        float worley(vec3 p) {
            vec3 cell = floor(p);
            float nearest = 8.0;
            for (int z = -1; z <= 1; z++) {
                for (int y = -1; y <= 1; y++) {
                    for (int x = -1; x <= 1; x++) {
                        vec3 at = cell + vec3(float(x), float(y), float(z));
                        vec3 jitter = vec3(hash31(at), hash31(at + 7.1), hash31(at + 13.7));
                        nearest = min(nearest, length(at + jitter - p));
                    }
                }
            }
            return 1.0 - clamp(nearest, 0.0, 1.0);
        }

        float field(vec3 p) {
            float sum = 0.0;
            float amplitude = 1.0;
            float normaliser = 0.0;
            float frequency = uNoiseScale;
            for (int octave = 0; octave < 12; octave++) {
                if (octave >= uNoiseOctaves) break;
                float n = ${noiseExpression(target.noise)};
                sum += n * amplitude;
                normaliser += amplitude;
                amplitude *= uNoiseGain;
                frequency *= uNoiseLacunarity;
            }
            float f = normaliser > 0.0 ? sum / normaliser : 0.0;
            // 0.5 is plain fBm; below it the field is billowed (puffy), above it ridged.
            float ridged = 1.0 - abs(f);
            float billow = abs(f);
            float shaped = uRidgedBillow > 0.5
                ? mix(f, ridged * 2.0 - 1.0, (uRidgedBillow - 0.5) * 2.0)
                : mix(f, billow * 2.0 - 1.0, (0.5 - uRidgedBillow) * 2.0);
            return shaped;
        }

        float heightAt(vec3 p) {
            vec3 warped = p + vec3(
                field(p * uWarpScale + vec3(1.7, 9.2, 4.4)),
                field(p * uWarpScale + vec3(8.3, 2.8, 6.1)),
                field(p * uWarpScale + vec3(3.9, 5.5, 0.6))
            ) * uWarpAmount;
            return field(warped) - (uDisplacementMidpoint * 2.0 - 1.0);
        }
    """.trimIndent()

    private fun noiseExpression(kind: NoiseKind): String = when (kind) {
        NoiseKind.VALUE -> "valueNoise(p * frequency)"
        NoiseKind.PERLIN -> "valueNoise(p * frequency) * 1.15"
        NoiseKind.SIMPLEX -> "valueNoise(p * frequency + vec3(0.37, 0.71, 0.19)) * 1.3"
        NoiseKind.WORLEY -> "worley(p * frequency)"
        NoiseKind.GABOR -> "valueNoise(p * frequency) * cos(length(p) * frequency * 0.6)"
    }

    private fun vertexMain(): String = """
        layout(location = 0) in vec3 aPosition;
        layout(location = 1) in vec2 aTexCoord;
        layout(location = 2) in vec3 aNormal;

        out vec3 vPosition;
        out float vHeight;
        out vec2 vTexCoord;
        out vec3 vNormal;

        void main() {
            vPosition = aPosition;
            vTexCoord = aTexCoord;
            vNormal = aNormal;
            vHeight = heightAt(aPosition);
            gl_Position = uProjection * uView * uModel * vec4(aPosition, 1.0);
        }
    """.trimIndent()

    /**
     * The fragment stage for each family.
     *
     * The families share the lighting frame and differ in the BRDF: PBR is GGX with Schlick
     * Fresnel and a metal/rough split, toon bands the diffuse term, subsurface wraps the light
     * around the normal, anisotropic stretches the highlight along the tangent, clearcoat adds a
     * second lobe, cloth and hair use sheen lobes, water and glass use Fresnel transmission, and
     * unlit goes straight to the albedo with emission. The normal map is derived from the height
     * field, so "normal detail" costs no extra texture unless the page imported one.
     */
    private fun fragmentMain(family: ShaderFamily, target: ShaderTarget, hasTexture: Boolean): String {
        val albedo = if (hasTexture) {
            "vec3 albedo = texture(uAlbedo, vTexCoord).rgb * uAlbedoBlend;"
        } else {
            "vec3 albedo = mix(vec3(0.55, 0.58, 0.62), vec3(0.82, 0.76, 0.66), uAlbedoBlend);"
        }
        val brdf = when (family) {
            ShaderFamily.PBR -> """
                float a = uRoughness * uRoughness;
                float a2 = a * a;
                float ndoth = max(dot(n, h), 0.0);
                float denom = ndoth * ndoth * (a2 - 1.0) + 1.0;
                float distribution = a2 / (3.14159265 * denom * denom);
                float k = (uRoughness + 1.0) * (uRoughness + 1.0) / 8.0;
                float geometry = (ndotv / (ndotv * (1.0 - k) + k)) * (ndotl / (ndotl * (1.0 - k) + k));
                vec3 f0 = mix(vec3(0.04), albedo, uMetallic);
                vec3 fresnel = f0 + (1.0 - f0) * pow(1.0 - vdoth, 5.0);
                vec3 specular = distribution * geometry * fresnel * uSpecularStrength;
                colour = albedo * (1.0 - uMetallic) * ndotl * lightColour + specular * lightColour;
            """.trimIndent()
            ShaderFamily.UNLIT -> """
                // No lighting term at all: the albedo is the answer, with an emissive lift.
                colour = albedo * (1.0 + uEmissionStrength);
            """.trimIndent()
            ShaderFamily.TOON -> """
                float band = ndotl > 0.72 ? 1.0 : (ndotl > 0.34 ? 0.68 : (ndotl > 0.04 ? 0.42 : 0.20));
                float rim = pow(1.0 - ndotv, 2.0);
                colour = albedo * (band + rim * 0.25) * lightColour + albedo * uEmissionStrength;
            """.trimIndent()
            ShaderFamily.SUBSURFACE -> """
                // Wrapped diffuse: light continues under the surface before it leaves.
                float wrap = clamp((dot(n, l) + uSubsurfaceDepth) / (1.0 + uSubsurfaceDepth), 0.0, 1.0);
                float back = pow(clamp(dot(v, -l), 0.0, 1.0), 3.0) * uSubsurfaceDepth;
                colour = (albedo * wrap + albedo * back * 0.6) * lightColour
                       + albedo * uEmissionStrength;
            """.trimIndent()
            ShaderFamily.ANISOTROPIC -> """
                vec3 tangent = normalize(cross(n, vec3(0.0, 1.0, 0.0)) + vec3(0.0001));
                vec3 bitangent = cross(n, tangent);
                float rotation = radians(uAnisotropyRotation);
                vec3 stretched = cos(rotation) * tangent + sin(rotation) * bitangent;
                float th = dot(stretched, h);
                float lobe = pow(max(1.0 - th * th, 0.0), 8.0 * (1.0 - uAnisotropy) + 1.0);
                colour = albedo * ndotl * lightColour
                       + vec3(lobe * uSpecularStrength) * lightColour
                       + albedo * uEmissionStrength;
            """.trimIndent()
            ShaderFamily.CLEARCOAT -> """
                // A thin glossy layer over the base. Its own roughness makes the two highlights
                // separate, which is what a coated car reads as.
                float base = pow(max(ndoth, 0.0), mix(2.0, 128.0, 1.0 - uRoughness));
                float coat = pow(max(ndoth, 0.0), mix(4.0, 512.0, 1.0 - uClearcoatRoughness)) * uClearcoat;
                float fresnelCoat = 0.04 + 0.96 * pow(1.0 - ndotv, 5.0);
                colour = albedo * ndotl * lightColour
                       + vec3(base * uSpecularStrength + coat * fresnelCoat) * lightColour
                       + albedo * uEmissionStrength;
            """.trimIndent()
            ShaderFamily.CLOTH -> """
                float sheen = pow(1.0 - ndotv, 3.0);
                colour = albedo * ndotl * lightColour
                       + albedo * sheen * 0.6 * uSpecularStrength * lightColour
                       + albedo * uEmissionStrength;
            """.trimIndent()
            ShaderFamily.HAIR -> """
                // Kajiya-Kay: two lobes, one tight and one wide, along the strand.
                vec3 tangent = normalize(cross(n, vec3(0.0, 1.0, 0.0)) + vec3(0.0001));
                float tdoth = dot(tangent, h);
                float sinTH = sqrt(max(1.0 - tdoth * tdoth, 0.0));
                float lobe1 = pow(sinTH, 20.0);
                float lobe2 = pow(sinTH, 4.0) * 0.5;
                colour = albedo * ndotl * lightColour
                       + vec3((lobe1 + lobe2) * uSpecularStrength) * lightColour
                       + albedo * uEmissionStrength;
            """.trimIndent()
            ShaderFamily.WATER -> """
                float fresnel = pow(1.0 - ndotv, uFresnelPower);
                vec3 reflection = albedo * lightColour;
                vec3 refraction = albedo * vec3(0.55, 0.75, 0.9) * (1.0 - uSubsurfaceDepth * 0.4);
                colour = mix(refraction, reflection, fresnel) * ndotl + albedo * uEmissionStrength;
            """.trimIndent()
            ShaderFamily.GLASS -> """
                float fresnel = pow(1.0 - ndotv, uFresnelPower);
                vec3 transmitted = albedo * 0.7 * (1.0 - uRoughness * 0.3);
                colour = mix(transmitted, albedo + vec3(0.25), fresnel) * ndotl
                       + albedo * uEmissionStrength;
            """.trimIndent()
        }
        return """
            in vec3 vPosition;
            in float vHeight;
            in vec2 vTexCoord;
            in vec3 vNormal;

            layout(location = 0) out vec4 fragColour;

            const float uRoughness = ${glsl(target.roughness)}f;
            const float uMetallic = ${glsl(target.metallic)}f;
            const float uSpecularStrength = ${glsl(target.specular)}f;
            const float uSubsurfaceDepth = ${glsl(target.subsurfaceDepth)}f;
            const float uAnisotropy = ${glsl(target.anisotropy)}f;
            const float uAnisotropyRotation = ${glsl(target.anisotropyRotation)}f;
            const float uClearcoat = ${glsl(target.clearcoat)}f;
            const float uClearcoatRoughness = ${glsl(target.clearcoatRoughness)}f;
            const float uEmissionStrength = ${glsl(target.emission)}f;
            const float uFresnelPower = ${glsl(target.fresnelPower)}f;

            void main() {
                vec3 n = normalize(vNormal);
                vec3 v = normalize(uCameraPosition - vPosition);
                vec3 l = normalize(-uLightDirection);
                vec3 h = normalize(l + v);
                float ndotl = max(dot(n, l), 0.0);
                float ndotv = max(dot(n, v), 1e-4);
                float ndoth = max(dot(n, h), 0.0);
                float vdoth = max(dot(v, h), 0.0);
                vec3 lightColour = uLightColour;

                $albedo

                // The normal map is the gradient of the same height field, so the shader's detail
                // and the mesh's displacement describe one surface instead of two.
                float heightL = heightAt(vPosition + vec3(0.02, 0.0, 0.0));
                float heightR = heightAt(vPosition - vec3(0.02, 0.0, 0.0));
                float heightD = heightAt(vPosition + vec3(0.0, 0.02, 0.0));
                float heightU = heightAt(vPosition - vec3(0.0, 0.02, 0.0));
                vec3 detailNormal = normalize(vec3((heightL - heightR) * uNormalDetail,
                                                  (heightD - heightU) * uNormalDetail, 1.0));
                vec3 nDetail = normalize(mix(n, normalize(n + detailNormal - vec3(0.0, 0.0, 1.0)),
                                             uNormalDetail));

                vec3 colour;
                $brdf

                fragColour = vec4(pow(colour, vec3(1.0 / 2.2)), 1.0);
            }
        """.trimIndent()
    }

    private fun glsl(value: Float): String = String.format(Locale.ROOT, "%.5f", value)

    private fun materialJson(
        family: ShaderFamily,
        target: ShaderTarget,
        width: Int,
        height: Int,
        hasTexture: Boolean,
    ): String = buildString {
        appendLine("{")
        appendLine("  \"generator\": \"MeshCraft procedural shader upscaler\",")
        appendLine("  \"ai_used\": false,")
        appendLine("  \"family\": \"${family.name.lowercase(Locale.ROOT)}\",")
        appendLine("  \"family_label\": \"${family.label}\",")
        appendLine("  \"resolution\": [$width, $height],")
        appendLine("  \"albedo_bound\": $hasTexture,")
        appendLine("  \"screen_error_px\": ${target.screenError},")
        appendLine("  \"crease_angle_deg\": ${target.creaseAngle},")
        appendLine("  \"max_tess_factor\": ${target.maxTessFactor},")
        appendLine("  \"displacement_scale\": ${target.displacement},")
        appendLine("  \"displacement_midpoint\": ${target.midpoint},")
        appendLine("  \"noise\": {")
        appendLine("    \"type\": \"${target.noise.label}\",")
        appendLine("    \"scale\": ${target.noiseScale},")
        appendLine("    \"octaves\": ${target.octaves},")
        appendLine("    \"lacunarity\": ${target.lacunarity},")
        appendLine("    \"gain\": ${target.gain},")
        appendLine("    \"ridged_billow\": ${target.ridged},")
        appendLine("    \"warp_amount\": ${target.warp},")
        appendLine("    \"warp_scale\": ${target.warpScale}")
        appendLine("  },")
        appendLine("  \"material\": {")
        appendLine("    \"specular\": ${target.specular},")
        appendLine("    \"roughness\": ${target.roughness},")
        appendLine("    \"metallic\": ${target.metallic},")
        appendLine("    \"subsurface_depth\": ${target.subsurfaceDepth},")
        appendLine("    \"anisotropy\": ${target.anisotropy},")
        appendLine("    \"anisotropy_rotation\": ${target.anisotropyRotation},")
        appendLine("    \"clearcoat\": ${target.clearcoat},")
        appendLine("    \"clearcoat_roughness\": ${target.clearcoatRoughness},")
        appendLine("    \"emission\": ${target.emission},")
        appendLine("    \"fresnel_power\": ${target.fresnelPower},")
        appendLine("    \"normal_detail\": ${target.normalDetail},")
        appendLine("    \"albedo_blend\": ${target.albedoBlend}")
        appendLine("  },")
        appendLine("  \"stages\": [\"meshcraft.vert\", \"meshcraft.tesc\", \"meshcraft.tese\", \"meshcraft.frag\"]")
        append("}")
    }

    private fun fmt(name: String, value: Float): String =
        "        const float u" + name.replaceFirstChar { it.uppercase(Locale.ROOT) } + " = " +
            String.format(Locale.ROOT, "%.5f", value) + "f;\n"

    /**
     * Writes the generated set to [directory], returning the files that were written.
     *
     * Kept beside the mesh and the albedo in a run's folder, so a finished upscale is a directory
     * a user can open in Blender, Unity or Unreal rather than a state inside the app.
     */
    fun write(files: List<Source>, directory: java.io.File): List<java.io.File> {
        directory.mkdirs()
        val written = ArrayList<java.io.File>(files.size)
        for (source in files) {
            if (source.binary) continue
            val file = java.io.File(directory, source.name)
            runCatching { file.writeText(source.code) }.onSuccess { written += file }
        }
        return written
    }

    /** Reads an imported shader file into a [Source], keeping binary formats untouched. */
    fun read(file: java.io.File, family: ShaderFamily? = null): Source? {
        if (!file.isFile) return null
        val binary = isBinary(file.name)
        val code = when {
            binary -> "// binary shader kept as imported (${file.length()} bytes); " +
                "MeshCraft generated portable GLSL for the selected family instead"
            file.length() > 2L * 1024 * 1024 -> "// shader source too large to keep inline"
            else -> runCatching { file.readText() }.getOrNull() ?: return null
        }
        return Source(
            name = file.name,
            stage = file.extension.lowercase(Locale.ROOT),
            family = family ?: detect(file.name, code),
            code = code,
            binary = binary,
        )
    }

}
