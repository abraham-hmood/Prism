package com.prism.launcher.meshcraft

/**
 * MeshCraft's parameters, and the preset shelf that fills them all in.
 *
 * The page is two jobs in one tab strip: a prompt that a text model expands before a game mesh
 * model draws a highly detailed asset, and a procedural bench that upscales an imported mesh, its
 * textures and its shaders without asking any model for anything. This file is the second job's
 * vocabulary -- every number the bench reads -- so the phone, the desktop and a headset panel all
 * speak the same one, and a preset means the same thing in each place.
 *
 * ## Why presets are data rather than code
 *
 * "Lifelike" is not a button that runs a different pipeline; it is a target. Unreal's Nanite look
 * is a million-plus triangles, one-pixel edges, a 4K albedo and a physically based material, and
 * setting those numbers is the whole of it. Keeping every preset as one [MeshCraftPreset] makes
 * that legible: a user can pick Lifelike and then change one field, and can read in the list what
 * the other twelve are.
 */
enum class ShaderFamily(val label: String, val detail: String) {
    PBR("Physically based (PBR)", "GGX specular with an energy-conserving metal/rough split"),
    UNLIT("Unlit / emissive (shadeless)", "The albedo straight to the screen, with emission"),
    TOON("Toon", "Banded diffuse with a hard rim, as cel animation shades"),
    SUBSURFACE("Subsurface scattering", "Light bleeding through thin areas of the surface"),
    ANISOTROPIC("Anisotropic", "Highlights stretched along a tangent, as brushed metal does"),
    CLEARCOAT("Clearcoat / layered", "A second glossy layer over the base material"),
    CLOTH("Cloth", "Sheen at grazing angles and no metal response"),
    HAIR("Hair", "Two specular lobes along a strand, as Kajiya's model shades hair"),
    WATER("Water", "Fresnel reflection over a depth-tinted refraction"),
    GLASS("Glass", "Transmission with roughness, refraction and an index of refraction"),
}

/** The noise the displacement and detail fields are built from. */
enum class NoiseKind(val label: String) {
    VALUE("Value"),
    PERLIN("Perlin gradient"),
    SIMPLEX("Simplex"),
    WORLEY("Worley cellular"),
    GABOR("Gabor"),
}

/** How a mesh is resampled: triangle budget, edge size, subdivision and the displacement field. */
data class MeshTarget(
    val polygons: Int = 1_500_000,
    /** The target triangle's edge, measured in target-texture pixels. One pixel is the floor. */
    val trianglePixels: Float = 1f,
    /** Subdivision-surface passes applied after the remesh. */
    val subdivision: Int = 4,
    /** 0 keeps the original edges, 1 spreads triangles into an even, isotropic field. */
    val isotropy: Float = 0.92f,
    /** The screen-space error budget, in pixels, the tessellation is asked to stay under. */
    val screenError: Float = 0.12f,
    val smoothStrength: Float = 0.55f,
    val creaseAngle: Float = 32f,
    val maxTessFactor: Float = 32f,
    /** Height of the displacement, as a fraction of the mesh's largest dimension. */
    val displacement: Float = 0.012f,
    /** The field value that maps to zero displacement, 0.5 being the middle of the field. */
    val midpoint: Float = 0.5f,
    val noise: NoiseKind = NoiseKind.PERLIN,
    val noiseScale: Float = 7f,
    val octaves: Int = 8,
    val lacunarity: Float = 2.1f,
    val gain: Float = 0.52f,
    /** 0 is billow (puffy forms), 0.5 plain fBm, 1 ridged (mountain ridges). */
    val ridged: Float = 0.45f,
    val warp: Float = 0.35f,
    val warpScale: Float = 4f,
)

/** The albedo's target size. The upscaler reads the source at whatever size it has. */
data class TextureTarget(
    val width: Int = 4096,
    val height: Int = 4096,
    /** How much synthesized grain and edge detail is added on top of the resample. */
    val detail: Float = 0.6f,
)

/**
 * Everything the shader side of the bench reads.
 *
 * The first group is the displacement/tessellation vocabulary shared with [MeshTarget]; the second
 * is the material the generated shader is written for; the last twelve are the extra procedural
 * shader controls (specular, roughness, metallic, subsurface depth, anisotropy and its rotation,
 * clearcoat and its roughness, emission, Fresnel power, normal detail and the albedo blend).
 */
data class ShaderTarget(
    val width: Int = 4096,
    val height: Int = 4096,
    val family: ShaderFamily = ShaderFamily.PBR,
    val screenError: Float = 0.12f,
    val smoothStrength: Float = 0.55f,
    val creaseAngle: Float = 32f,
    val maxTessFactor: Float = 32f,
    val displacement: Float = 0.012f,
    val midpoint: Float = 0.5f,
    val noise: NoiseKind = NoiseKind.PERLIN,
    val noiseScale: Float = 7f,
    val octaves: Int = 8,
    val lacunarity: Float = 2.1f,
    val gain: Float = 0.52f,
    val ridged: Float = 0.45f,
    val warp: Float = 0.35f,
    val warpScale: Float = 4f,
    val specular: Float = 0.6f,
    val roughness: Float = 0.42f,
    val metallic: Float = 0f,
    val subsurfaceDepth: Float = 0.3f,
    val anisotropy: Float = 0f,
    val anisotropyRotation: Float = 0f,
    val clearcoat: Float = 0f,
    val clearcoatRoughness: Float = 0.1f,
    val emission: Float = 0f,
    val fresnelPower: Float = 5f,
    val normalDetail: Float = 0.6f,
    val albedoBlend: Float = 0.85f,
)

/** One entry on the prebuilt shelf: a full set of targets for all three upscalers. */
data class MeshCraftPreset(
    val id: String,
    val label: String,
    val detail: String,
    val mesh: MeshTarget,
    val texture: TextureTarget,
    val shader: ShaderTarget,
)

/**
 * The thirteen prebuilt targets.
 *
 * Lifelike is the Nanite-scale entry: 1.5 million triangles, one-pixel edges, four subdivision
 * passes, a 4K albedo and 4K procedural shader maps. The rest fall away from it along the axis
 * their name describes -- a cartoon needs a thousandth of those polygons and a toon ramp, a VR
 * target needs a small budget and a flat material -- so choosing one is choosing a whole look, and
 * every field is still editable afterwards.
 */
object MeshCraftPresets {

    private fun mesh(
        polygons: Int,
        pixels: Float,
        subdivision: Int,
        isotropy: Float,
        screenError: Float,
        smooth: Float,
        crease: Float,
        tess: Float,
        displacement: Float,
        midpoint: Float,
        noise: NoiseKind,
        noiseScale: Float,
        octaves: Int,
        lacunarity: Float,
        gain: Float,
        ridged: Float,
        warp: Float,
        warpScale: Float,
    ) = MeshTarget(
        polygons = polygons,
        trianglePixels = pixels,
        subdivision = subdivision,
        isotropy = isotropy,
        screenError = screenError,
        smoothStrength = smooth,
        creaseAngle = crease,
        maxTessFactor = tess,
        displacement = displacement,
        midpoint = midpoint,
        noise = noise,
        noiseScale = noiseScale,
        octaves = octaves,
        lacunarity = lacunarity,
        gain = gain,
        ridged = ridged,
        warp = warp,
        warpScale = warpScale,
    )

    /** The shader side, inheriting the displacement vocabulary so a look stays coherent. */
    private fun shader(
        mesh: MeshTarget,
        width: Int,
        height: Int,
        family: ShaderFamily,
        specular: Float,
        roughness: Float,
        metallic: Float,
        subsurface: Float,
        anisotropy: Float,
        anisotropyRotation: Float,
        clearcoat: Float,
        clearcoatRoughness: Float,
        emission: Float,
        fresnel: Float,
        normalDetail: Float,
        albedoBlend: Float,
    ) = ShaderTarget(
        width = width,
        height = height,
        family = family,
        screenError = mesh.screenError,
        smoothStrength = mesh.smoothStrength,
        creaseAngle = mesh.creaseAngle,
        maxTessFactor = mesh.maxTessFactor,
        displacement = mesh.displacement,
        midpoint = mesh.midpoint,
        noise = mesh.noise,
        noiseScale = mesh.noiseScale,
        octaves = mesh.octaves,
        lacunarity = mesh.lacunarity,
        gain = mesh.gain,
        ridged = mesh.ridged,
        warp = mesh.warp,
        warpScale = mesh.warpScale,
        specular = specular,
        roughness = roughness,
        metallic = metallic,
        subsurfaceDepth = subsurface,
        anisotropy = anisotropy,
        anisotropyRotation = anisotropyRotation,
        clearcoat = clearcoat,
        clearcoatRoughness = clearcoatRoughness,
        emission = emission,
        fresnelPower = fresnel,
        normalDetail = normalDetail,
        albedoBlend = albedoBlend,
    )

    private fun preset(
        id: String,
        label: String,
        detail: String,
        mesh: MeshTarget,
        textureSize: Int,
        family: ShaderFamily,
        shaderSize: Int,
        specular: Float = 0.6f,
        roughness: Float = 0.42f,
        metallic: Float = 0f,
        subsurface: Float = 0.3f,
        anisotropy: Float = 0f,
        anisotropyRotation: Float = 0f,
        clearcoat: Float = 0f,
        clearcoatRoughness: Float = 0.1f,
        emission: Float = 0f,
        fresnel: Float = 5f,
        normalDetail: Float = 0.6f,
        albedoBlend: Float = 0.85f,
        detailFactor: Float = 0.6f,
    ) = MeshCraftPreset(
        id = id,
        label = label,
        detail = detail,
        mesh = mesh,
        texture = TextureTarget(textureSize, textureSize, detailFactor),
        shader = shader(
            mesh = mesh,
            width = shaderSize,
            height = shaderSize,
            family = family,
            specular = specular,
            roughness = roughness,
            metallic = metallic,
            subsurface = subsurface,
            anisotropy = anisotropy,
            anisotropyRotation = anisotropyRotation,
            clearcoat = clearcoat,
            clearcoatRoughness = clearcoatRoughness,
            emission = emission,
            fresnel = fresnel,
            normalDetail = normalDetail,
            albedoBlend = albedoBlend,
        ),
    )

    val all: List<MeshCraftPreset> = listOf(
        preset(
            id = "lifelike",
            label = "Lifelike — Nanite scale",
            detail = "Unreal Engine 5 Nanite-scale: 1.5M triangles, 1 px edges, 4K albedo and PBR",
            mesh = mesh(1_500_000, 1f, 4, 0.92f, 0.12f, 0.55f, 32f, 32f, 0.012f, 0.5f, NoiseKind.PERLIN, 7f, 8, 2.1f, 0.52f, 0.45f, 0.35f, 4f),
            textureSize = 4096,
            family = ShaderFamily.PBR,
            shaderSize = 4096,
        ),
        preset(
            id = "anime",
            label = "Anime",
            detail = "Cel shading with clean 2 px edges, a soft displacement and 2K toon maps",
            mesh = mesh(180_000, 2f, 2, 0.7f, 0.35f, 0.7f, 55f, 4f, 0.004f, 0.5f, NoiseKind.SIMPLEX, 5f, 4, 2f, 0.5f, 0.35f, 0.15f, 3f),
            textureSize = 2048,
            family = ShaderFamily.TOON,
            shaderSize = 2048,
            specular = 0.25f, roughness = 0.6f, normalDetail = 0.25f, albedoBlend = 0.9f,
        ),
        preset(
            id = "cartoon",
            label = "Cartoon",
            detail = "Bold, readable shapes at 3 px edges, flat colour and hard bands",
            mesh = mesh(120_000, 3f, 1, 0.55f, 0.6f, 0.75f, 70f, 2f, 0.003f, 0.5f, NoiseKind.VALUE, 4f, 3, 2f, 0.5f, 0.3f, 0.1f, 2f),
            textureSize = 1024,
            family = ShaderFamily.TOON,
            shaderSize = 1024,
            specular = 0.15f, roughness = 0.7f, normalDetail = 0.15f, albedoBlend = 0.95f,
        ),
        preset(
            id = "claymation",
            label = "Claymation",
            detail = "Soft plasticine forms with cellular fingerprints and a matte finish",
            mesh = mesh(260_000, 2f, 2, 0.6f, 0.4f, 0.8f, 60f, 6f, 0.01f, 0.45f, NoiseKind.WORLEY, 9f, 4, 2f, 0.5f, 0.35f, 0.25f, 3.5f),
            textureSize = 2048,
            family = ShaderFamily.PBR,
            shaderSize = 2048,
            specular = 0.3f, roughness = 0.72f, normalDetail = 0.45f, albedoBlend = 0.8f,
        ),
        preset(
            id = "low_poly",
            label = "Low poly",
            detail = "A 20k-triangle budget with flat shading and an unlit material",
            mesh = mesh(20_000, 6f, 0, 0.2f, 1f, 0.1f, 85f, 1f, 0f, 0.5f, NoiseKind.VALUE, 3f, 1, 2f, 0.5f, 0.5f, 0f, 1f),
            textureSize = 1024,
            family = ShaderFamily.UNLIT,
            shaderSize = 1024,
            specular = 0f, roughness = 1f, metallic = 0f, normalDetail = 0.05f, albedoBlend = 1f,
            detailFactor = 0.3f,
        ),
        preset(
            id = "stylized_real",
            label = "Stylized realistic",
            detail = "The game look between anime and realism: 600k triangles, 1.5 px edges",
            mesh = mesh(600_000, 1.5f, 3, 0.85f, 0.22f, 0.5f, 45f, 16f, 0.008f, 0.5f, NoiseKind.PERLIN, 6.5f, 6, 2.05f, 0.5f, 0.4f, 0.3f, 3.5f),
            textureSize = 4096,
            family = ShaderFamily.PBR,
            shaderSize = 4096,
            roughness = 0.38f, specular = 0.7f, normalDetail = 0.55f,
        ),
        preset(
            id = "hard_surface",
            label = "Hard surface / sci-fi",
            detail = "Dense panels with 30-degree creases, brushed metal and 1 px edges",
            mesh = mesh(900_000, 1f, 2, 0.95f, 0.15f, 0.2f, 28f, 24f, 0.006f, 0.55f, NoiseKind.GABOR, 8f, 6, 2.2f, 0.55f, 0.25f, 0.2f, 5f),
            textureSize = 4096,
            family = ShaderFamily.ANISOTROPIC,
            shaderSize = 4096,
            specular = 0.9f, roughness = 0.3f, metallic = 0.7f, anisotropy = 0.7f, normalDetail = 0.5f,
        ),
        preset(
            id = "fantasy",
            label = "Fantasy",
            detail = "Ornate organic detail with ridged noise and a clearcoat over PBR",
            mesh = mesh(700_000, 1.5f, 3, 0.8f, 0.25f, 0.5f, 40f, 16f, 0.02f, 0.5f, NoiseKind.SIMPLEX, 6f, 6, 2.1f, 0.52f, 0.6f, 0.45f, 4f),
            textureSize = 4096,
            family = ShaderFamily.CLEARCOAT,
            shaderSize = 2048,
            specular = 0.7f, roughness = 0.4f, metallic = 0.15f, clearcoat = 0.6f, clearcoatRoughness = 0.08f,
        ),
        preset(
            id = "horror_grit",
            label = "Horror grit",
            detail = "Cellular damage, puffy displacement and a thin, waxy subsurface look",
            mesh = mesh(450_000, 2f, 2, 0.7f, 0.35f, 0.45f, 50f, 12f, 0.03f, 0.42f, NoiseKind.WORLEY, 10f, 6, 2.15f, 0.55f, 0.2f, 0.65f, 6f),
            textureSize = 2048,
            family = ShaderFamily.SUBSURFACE,
            shaderSize = 2048,
            specular = 0.35f, roughness = 0.55f, subsurface = 0.7f, normalDetail = 0.7f,
        ),
        preset(
            id = "organic",
            label = "Organic / creature",
            detail = "Billowed skin at 800k triangles, 4K albedo and real subsurface depth",
            mesh = mesh(800_000, 1f, 3, 0.9f, 0.2f, 0.6f, 60f, 16f, 0.025f, 0.5f, NoiseKind.PERLIN, 5.5f, 7, 2.05f, 0.5f, 0.15f, 0.3f, 3f),
            textureSize = 4096,
            family = ShaderFamily.SUBSURFACE,
            shaderSize = 4096,
            specular = 0.4f, roughness = 0.5f, subsurface = 0.85f, normalDetail = 0.55f,
        ),
        preset(
            id = "architectural",
            label = "Architectural",
            detail = "Square edges kept square: 25-degree creases, 500k triangles, matte stone",
            mesh = mesh(500_000, 2f, 2, 0.9f, 0.25f, 0.15f, 25f, 8f, 0.004f, 0.5f, NoiseKind.VALUE, 4f, 4, 2f, 0.5f, 0.4f, 0.1f, 2f),
            textureSize = 4096,
            family = ShaderFamily.PBR,
            shaderSize = 2048,
            specular = 0.35f, roughness = 0.78f, normalDetail = 0.35f, albedoBlend = 0.9f,
        ),
        preset(
            id = "vr_optimized",
            label = "VR optimised",
            detail = "90k triangles and a 1K material: the stereoscopic frame budget, kept cheap",
            mesh = mesh(90_000, 4f, 1, 0.6f, 0.5f, 0.3f, 70f, 2f, 0.003f, 0.5f, NoiseKind.VALUE, 4f, 3, 2f, 0.5f, 0.5f, 0.1f, 2f),
            textureSize = 1024,
            family = ShaderFamily.PBR,
            shaderSize = 1024,
            specular = 0.4f, roughness = 0.55f, normalDetail = 0.2f, albedoBlend = 0.85f,
            detailFactor = 0.35f,
        ),
        preset(
            id = "sci_fi",
            label = "Sci-fi hologram",
            detail = "A million triangles with an emissive fresnel edge, unlit and glowing",
            mesh = mesh(1_000_000, 1f, 3, 0.95f, 0.15f, 0.25f, 30f, 24f, 0.01f, 0.55f, NoiseKind.GABOR, 9f, 5, 2.2f, 0.55f, 0.35f, 0.5f, 6f),
            textureSize = 4096,
            family = ShaderFamily.UNLIT,
            shaderSize = 2048,
            specular = 0f, roughness = 1f, emission = 1.6f, fresnel = 2.5f, normalDetail = 0.3f,
        ),
    )

    fun byId(id: String): MeshCraftPreset = all.firstOrNull { it.id == id } ?: all.first()

    val default: MeshCraftPreset get() = all.first()
}
