package com.prism.core

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.aether.look.AppearanceCatalog
import com.prism.launcher.aether.look.AuthoredGarments
import com.prism.launcher.aether.look.GarmentSpec
import java.io.File
import kotlin.test.Test

/**
 * Writes the wardrobe's garment cuts for the batch drape (`tools/aether/drape_all.py`): one entry per cut with the
 * numbers that define it (hem, neckline, straps, sleeve and leg length, skirt length and flare, slit, fit, weave) and
 * the `.pgar` file its drape is saved as.
 *
 * Runs only when AETHER_GARMENT_MANIFEST names an output directory; writes `manifest.json` there.
 */
class AetherGarmentManifestExportTest {

    @Test
    fun exportEveryCut() {
        val out = System.getenv("AETHER_GARMENT_MANIFEST")?.let(::File) ?: return
        out.mkdirs()
        val manifest = JSONArray()
        val seen = HashSet<String>()
        for (family in AppearanceCatalog.families) for (subtype in family.subtypes) for (item in subtype.items) {
            val spec = item.spec as? GarmentSpec ?: continue
            if (spec.cut.isEmpty() || !seen.add(spec.cut)) continue
            manifest.put(JSONObject().put("cut", spec.cut).put("file", AuthoredGarments.fileFor(spec.cut).removeSuffix(".pgar"))
                .put("slot", spec.slot.name).put("subtype", subtype.id).put("fit", spec.fit.toDouble()).put("sleeve", spec.sleeve.toDouble())
                .put("bottom", spec.bottom.name).put("coversTorso", spec.coversTorso).put("skirtLength", spec.skirtLength.toDouble())
                .put("legLength", spec.legLength.toDouble()).put("straps", spec.straps.name).put("neckline", spec.neckline.name)
                .put("weave", spec.fabric.weave.name).put("hem", spec.hem.toDouble()).put("necklineDepth", spec.necklineDepth.toDouble())
                .put("waist", spec.waist.toDouble()).put("skirtFlare", spec.skirtFlare.toDouble()).put("slit", spec.slit.toDouble()))
        }
        File(out, "manifest.json").writeText(manifest.toString())
        println("exported ${manifest.length()} cuts to $out")
    }
}
