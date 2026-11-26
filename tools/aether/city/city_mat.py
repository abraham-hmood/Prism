"""
Physically based materials for the procedural city (Blender, Cycles), from scanned CC0 texture sets (Poly Haven,
fetched by fetch_textures.py into F:/AetherDrape/city/tex) layered with procedural wear:

  * every scanned surface is mapped in object (world-scale) coordinates, so a facade's stone blocks and a pavement's
    slabs keep their real size on any module, and a per-instance random hue/value shift stops repeats from reading;
  * grime gathers where it does in a city -- a dirt band up the first metre of every wall, streaks running down from
    sills and cornices (a noise stretched vertically), soot in cavities (Cycles' AO node), edge wear on corners;
  * glass is a thin dielectric with a per-instance chance of a lit room behind it (the module's own interior geometry
    carries an emissive ceiling panel whose strength the city's mood sets through the "CityNight" node group).

Call `materials()` once per scene; it returns a dict name -> material and is idempotent.
"""
import os

import bpy

TEX = os.environ.get("CITY_TEX", r"F:\AetherDrape\city\tex")


def _img(name):
    path = os.path.join(TEX, name)
    for ext in ("jpg", "png"):
        p = f"{path}.{ext}"
        if os.path.exists(p):
            im = bpy.data.images.get(os.path.basename(p)) or bpy.data.images.load(p, check_existing=True)
            return im
    return None


def _nodes(mat):
    mat.use_nodes = True
    nt = mat.node_tree
    for n in list(nt.nodes):
        nt.nodes.remove(n)
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    nt.links.new(bsdf.outputs[0], out.inputs[0])
    return nt, bsdf, out


def _inp(node, *names):
    for n in names:
        if n in node.inputs:
            return node.inputs[n]
    raise KeyError(names)


def _mapping(nt, scale, space="Object"):
    tc = nt.nodes.new("ShaderNodeTexCoord")
    mp = nt.nodes.new("ShaderNodeMapping")
    mp.inputs["Scale"].default_value = (1 / scale, 1 / scale, 1 / scale)
    nt.links.new(tc.outputs[space], mp.inputs["Vector"])
    return mp


def _tri(nt, image, vec, colour=False):
    """Box (tri-planar) projection of a world-scale texture: walls, ledges and soffits all get it the right way up."""
    t = nt.nodes.new("ShaderNodeTexImage")
    t.image = image
    t.projection = "BOX"
    t.projection_blend = 0.2
    if not colour and image is not None:
        image.colorspace_settings.name = "Non-Color"
    nt.links.new(vec, t.inputs["Vector"])
    return t


def scanned(name, tex, scale, tint=(1, 1, 1, 1), rough_mul=1.0, grime=0.6, bump=1.0, hue_var=0.04):
    """A scanned PBR surface at real scale, varied per instance, with city grime."""
    mat = bpy.data.materials.get(name) or bpy.data.materials.new(name)
    nt, bsdf, out = _nodes(mat)
    mp = _mapping(nt, scale)
    diff, nor, rough, ao = (_img(f"{tex}_{k}") for k in ("diff", "nor", "rough", "ao"))
    col = _tri(nt, diff, mp.outputs[0], colour=True)
    # Per-instance variation: a little hue and value, so a thousand identical bays are a thousand stones.
    oi = nt.nodes.new("ShaderNodeObjectInfo")
    hsv = nt.nodes.new("ShaderNodeHueSaturation")
    var = nt.nodes.new("ShaderNodeMath"); var.operation = "MULTIPLY_ADD"
    nt.links.new(oi.outputs["Random"], var.inputs[0]); var.inputs[1].default_value = hue_var * 2; var.inputs[2].default_value = 0.5 - hue_var
    nt.links.new(var.outputs[0], hsv.inputs["Hue"])
    val = nt.nodes.new("ShaderNodeMath"); val.operation = "MULTIPLY_ADD"
    nt.links.new(oi.outputs["Random"], val.inputs[0]); val.inputs[1].default_value = 0.25; val.inputs[2].default_value = 0.88
    nt.links.new(val.outputs[0], hsv.inputs["Value"])
    nt.links.new(col.outputs["Color"], hsv.inputs["Color"])
    tint_n = nt.nodes.new("ShaderNodeMix"); tint_n.data_type = "RGBA"; tint_n.blend_type = "MULTIPLY"
    tint_n.inputs["Factor"].default_value = 1.0
    nt.links.new(hsv.outputs[0], tint_n.inputs[6]); tint_n.inputs[7].default_value = tint
    # Grime: the first metre of every wall, vertical streaks, and the dark of cavities.
    geo = nt.nodes.new("ShaderNodeNewGeometry")
    sep = nt.nodes.new("ShaderNodeSeparateXYZ"); nt.links.new(geo.outputs["Position"], sep.inputs[0])
    band = nt.nodes.new("ShaderNodeMapRange"); band.inputs["From Min"].default_value = 1.4; band.inputs["From Max"].default_value = 0.0
    nt.links.new(sep.outputs["Z"], band.inputs["Value"])
    streak_v = nt.nodes.new("ShaderNodeMapping"); streak_v.inputs["Scale"].default_value = (6.0, 6.0, 0.35)
    nt.links.new(geo.outputs["Position"], streak_v.inputs["Vector"])
    streak = nt.nodes.new("ShaderNodeTexNoise"); streak.inputs["Scale"].default_value = 2.0; streak.inputs["Detail"].default_value = 6.0
    nt.links.new(streak_v.outputs[0], streak.inputs["Vector"])
    sramp = nt.nodes.new("ShaderNodeMapRange"); sramp.inputs["From Min"].default_value = 0.55; sramp.inputs["From Max"].default_value = 0.8
    nt.links.new(streak.outputs["Fac"], sramp.inputs["Value"])
    aon = nt.nodes.new("ShaderNodeAmbientOcclusion"); aon.inputs["Distance"].default_value = 0.35
    cav = nt.nodes.new("ShaderNodeMath"); cav.operation = "SUBTRACT"; cav.inputs[0].default_value = 1.0
    nt.links.new(aon.outputs["AO"], cav.inputs[1])
    g1 = nt.nodes.new("ShaderNodeMath"); g1.operation = "MAXIMUM"; nt.links.new(band.outputs[0], g1.inputs[0]); nt.links.new(sramp.outputs[0], g1.inputs[1])
    g2 = nt.nodes.new("ShaderNodeMath"); g2.operation = "MAXIMUM"; nt.links.new(g1.outputs[0], g2.inputs[0]); nt.links.new(cav.outputs[0], g2.inputs[1])
    gm = nt.nodes.new("ShaderNodeMath"); gm.operation = "MULTIPLY"; gm.inputs[1].default_value = grime; nt.links.new(g2.outputs[0], gm.inputs[0])
    dirty = nt.nodes.new("ShaderNodeMix"); dirty.data_type = "RGBA"; dirty.blend_type = "MULTIPLY"
    nt.links.new(gm.outputs[0], dirty.inputs["Factor"]); nt.links.new(tint_n.outputs[2], dirty.inputs[6]); dirty.inputs[7].default_value = (0.42, 0.38, 0.33, 1)
    if ao is not None:
        aot = _tri(nt, ao, mp.outputs[0])
        aom = nt.nodes.new("ShaderNodeMix"); aom.data_type = "RGBA"; aom.blend_type = "MULTIPLY"; aom.inputs["Factor"].default_value = 0.7
        nt.links.new(dirty.outputs[2], aom.inputs[6]); nt.links.new(aot.outputs["Color"], aom.inputs[7])
        nt.links.new(aom.outputs[2], _inp(bsdf, "Base Color"))
    else:
        nt.links.new(dirty.outputs[2], _inp(bsdf, "Base Color"))
    if rough is not None:
        rt = _tri(nt, rough, mp.outputs[0])
        rm = nt.nodes.new("ShaderNodeMath"); rm.operation = "MULTIPLY"; rm.inputs[1].default_value = rough_mul
        nt.links.new(rt.outputs["Color"], rm.inputs[0])
        rg = nt.nodes.new("ShaderNodeMath"); rg.operation = "ADD"; nt.links.new(rm.outputs[0], rg.inputs[0]); nt.links.new(gm.outputs[0], rg.inputs[1])
        rc = nt.nodes.new("ShaderNodeClamp"); nt.links.new(rg.outputs[0], rc.inputs[0])
        nt.links.new(rc.outputs[0], _inp(bsdf, "Roughness"))
    if nor is not None:
        nm = nt.nodes.new("ShaderNodeNormalMap"); nm.inputs["Strength"].default_value = bump
        nt.links.new(_tri(nt, nor, mp.outputs[0]).outputs["Color"], nm.inputs["Color"])
        nt.links.new(nm.outputs[0], _inp(bsdf, "Normal"))
    return mat


def flat(name, colour, rough=0.5, metal=0.0, coat=0.0, emission=None, strength=0.0, var=0.0):
    mat = bpy.data.materials.get(name) or bpy.data.materials.new(name)
    nt, bsdf, out = _nodes(mat)
    if var > 0:
        oi = nt.nodes.new("ShaderNodeObjectInfo")
        ramp = nt.nodes.new("ShaderNodeValToRGB")
        ramp.color_ramp.elements[0].color = colour
        ramp.color_ramp.elements[1].color = tuple(min(1.0, c * (1 + var)) if i < 3 else 1 for i, c in enumerate(colour))
        nt.links.new(oi.outputs["Random"], ramp.inputs[0])
        nt.links.new(ramp.outputs[0], _inp(bsdf, "Base Color"))
    else:
        _inp(bsdf, "Base Color").default_value = colour
    _inp(bsdf, "Roughness").default_value = rough
    _inp(bsdf, "Metallic").default_value = metal
    if coat > 0:
        _inp(bsdf, "Coat Weight", "Clearcoat").default_value = coat
    if emission is not None:
        _inp(bsdf, "Emission Color", "Emission").default_value = emission
        _inp(bsdf, "Emission Strength").default_value = strength
    return mat


def night_value():
    """The city's one day/night switch: a shader node group with a single value (0 day .. 1 night) that every night-lit
    material reads; city_scene.mood sets it."""
    ng = bpy.data.node_groups.get("CityNight")
    if ng is None:
        ng = bpy.data.node_groups.new("CityNight", "ShaderNodeTree")
        ng.interface.new_socket("Night", in_out="OUTPUT", socket_type="NodeSocketFloat")
        v = ng.nodes.new("ShaderNodeValue"); v.name = "Night"; v.outputs[0].default_value = 0.0
        o = ng.nodes.new("NodeGroupOutput")
        ng.links.new(v.outputs[0], o.inputs[0])
    return ng


def set_night(value):
    night_value().nodes["Night"].outputs[0].default_value = float(value)


def night_emitter(name, colour, day=0.0, night=8.0, chance=1.0):
    """An emitter whose strength follows the mood (the "CityNight" group's value, set by city_scene.mood) and, with [chance] < 1, is on only for that share of instances -- lit rooms."""
    mat = bpy.data.materials.get(name) or bpy.data.materials.new(name)
    nt, bsdf, out = _nodes(mat)
    _inp(bsdf, "Base Color").default_value = (0.8, 0.78, 0.72, 1)
    _inp(bsdf, "Emission Color", "Emission").default_value = colour
    nv = nt.nodes.new("ShaderNodeGroup"); nv.node_tree = night_value()
    lerp = nt.nodes.new("ShaderNodeMapRange"); lerp.inputs["To Min"].default_value = day; lerp.inputs["To Max"].default_value = night
    nt.links.new(nv.outputs[0], lerp.inputs["Value"])
    oi = nt.nodes.new("ShaderNodeObjectInfo")
    on = nt.nodes.new("ShaderNodeMath"); on.operation = "LESS_THAN"; on.inputs[1].default_value = chance
    nt.links.new(oi.outputs["Random"], on.inputs[0])
    warmth = nt.nodes.new("ShaderNodeMix"); warmth.data_type = "RGBA"
    cool = nt.nodes.new("ShaderNodeMath"); cool.operation = "MULTIPLY"; cool.inputs[1].default_value = 0.35
    nt.links.new(oi.outputs["Random"], cool.inputs[0]); nt.links.new(cool.outputs[0], warmth.inputs["Factor"])
    warmth.inputs[6].default_value = colour; warmth.inputs[7].default_value = (0.85, 0.92, 1.0, 1)
    nt.links.new(warmth.outputs[2], _inp(bsdf, "Emission Color", "Emission"))
    m = nt.nodes.new("ShaderNodeMath"); m.operation = "MULTIPLY"
    nt.links.new(lerp.outputs[0], m.inputs[0]); nt.links.new(on.outputs[0], m.inputs[1])
    nt.links.new(m.outputs[0], _inp(bsdf, "Emission Strength"))
    return mat


def glass(name, tint=(0.72, 0.8, 0.82, 1), rough=0.02):
    mat = bpy.data.materials.get(name) or bpy.data.materials.new(name)
    nt, bsdf, out = _nodes(mat)
    _inp(bsdf, "Base Color").default_value = tint
    _inp(bsdf, "Roughness").default_value = rough
    _inp(bsdf, "IOR").default_value = 1.52
    _inp(bsdf, "Transmission Weight", "Transmission").default_value = 1.0
    # Thin glass: refraction would shift the rooms behind it; a real pane barely does.
    lp = nt.nodes.new("ShaderNodeLightPath")
    tr = nt.nodes.new("ShaderNodeBsdfTransparent"); tr.inputs[0].default_value = tint
    mix = nt.nodes.new("ShaderNodeMixShader")
    fres = nt.nodes.new("ShaderNodeLayerWeight"); fres.inputs["Blend"].default_value = 0.12
    nt.links.new(fres.outputs["Fresnel"], mix.inputs[0])
    gl = nt.nodes.new("ShaderNodeBsdfGlossy"); gl.inputs["Roughness"].default_value = rough
    nt.links.new(tr.outputs[0], mix.inputs[1]); nt.links.new(gl.outputs[0], mix.inputs[2])
    sel = nt.nodes.new("ShaderNodeMixShader")
    nt.links.new(lp.outputs["Is Shadow Ray"], sel.inputs[0])
    nt.links.new(mix.outputs[0], sel.inputs[1]); nt.links.new(tr.outputs[0], sel.inputs[2])
    nt.links.new(sel.outputs[0], out.inputs[0])
    return mat


def leaf_card(name, colour=(0.09, 0.2, 0.05, 1)):
    """Leaf cards: each card's UV square cut into a spray of pointed leaves (alpha), the leaves varied in tone, backlit
    light passing through them (translucency) -- foliage, not green lumps."""
    mat = bpy.data.materials.get(name) or bpy.data.materials.new(name)
    nt, bsdf, out = _nodes(mat)
    uv = nt.nodes.new("ShaderNodeTexCoord")
    vor = nt.nodes.new("ShaderNodeTexVoronoi"); vor.inputs["Scale"].default_value = 3.2
    vor.feature = "F1"
    sep = nt.nodes.new("ShaderNodeSeparateXYZ")
    nt.links.new(uv.outputs["UV"], vor.inputs["Vector"])
    # A leaf: the voronoi cell around each seed, pinched -- distance below a threshold that tightens towards the tip.
    leaf = nt.nodes.new("ShaderNodeMath"); leaf.operation = "LESS_THAN"; leaf.inputs[1].default_value = 0.34
    nt.links.new(vor.outputs["Distance"], leaf.inputs[0])
    # Keep the card's corners empty (round sprays, not squares).
    nt.links.new(uv.outputs["UV"], sep.inputs[0])
    dx = nt.nodes.new("ShaderNodeMath"); dx.operation = "SUBTRACT"; dx.inputs[1].default_value = 0.5; nt.links.new(sep.outputs["X"], dx.inputs[0])
    dy = nt.nodes.new("ShaderNodeMath"); dy.operation = "SUBTRACT"; dy.inputs[1].default_value = 0.5; nt.links.new(sep.outputs["Y"], dy.inputs[0])
    cv = nt.nodes.new("ShaderNodeCombineXYZ"); nt.links.new(dx.outputs[0], cv.inputs[0]); nt.links.new(dy.outputs[0], cv.inputs[1])
    ln = nt.nodes.new("ShaderNodeVectorMath"); ln.operation = "LENGTH"; nt.links.new(cv.outputs[0], ln.inputs[0])
    disc = nt.nodes.new("ShaderNodeMath"); disc.operation = "LESS_THAN"; disc.inputs[1].default_value = 0.5; nt.links.new(ln.outputs["Value"], disc.inputs[0])
    alpha = nt.nodes.new("ShaderNodeMath"); alpha.operation = "MULTIPLY"; nt.links.new(leaf.outputs[0], alpha.inputs[0]); nt.links.new(disc.outputs[0], alpha.inputs[1])
    tone = nt.nodes.new("ShaderNodeValToRGB")
    tone.color_ramp.elements[0].color = (colour[0] * 0.6, colour[1] * 0.75, colour[2] * 0.5, 1)
    tone.color_ramp.elements[1].color = (colour[0] * 1.8, colour[1] * 1.5, colour[2] * 1.1, 1)
    nt.links.new(vor.outputs["Color"], tone.inputs[0])
    nt.links.new(tone.outputs[0], _inp(bsdf, "Base Color"))
    _inp(bsdf, "Roughness").default_value = 0.55
    tr = _inp(bsdf, "Subsurface Weight", "Subsurface")
    tr.default_value = 0.0
    _inp(bsdf, "Alpha").default_value = 1.0
    nt.links.new(alpha.outputs[0], _inp(bsdf, "Alpha"))
    # Light through the leaves: a translucent lobe mixed in.
    trans = nt.nodes.new("ShaderNodeBsdfTranslucent"); nt.links.new(tone.outputs[0], trans.inputs[0])
    mix = nt.nodes.new("ShaderNodeMixShader"); mix.inputs[0].default_value = 0.3
    nt.links.new(bsdf.outputs[0], mix.inputs[1]); nt.links.new(trans.outputs[0], mix.inputs[2])
    hole = nt.nodes.new("ShaderNodeBsdfTransparent")
    cut = nt.nodes.new("ShaderNodeMixShader"); nt.links.new(alpha.outputs[0], cut.inputs[0])
    nt.links.new(hole.outputs[0], cut.inputs[1]); nt.links.new(mix.outputs[0], cut.inputs[2])
    nt.links.new(cut.outputs[0], out.inputs[0])
    return mat


def materials():
    return {
        "stone": scanned("CITY_Limestone", "large_sandstone_blocks_01", 2.4, tint=(1.05, 1.0, 0.92, 1), grime=0.55, hue_var=0.02),
        "stone_smooth": scanned("CITY_LimestoneSmooth", "plastered_stone_wall", 2.0, tint=(1.0, 0.97, 0.9, 1), grime=0.5),
        "granite": scanned("CITY_Granite", "granite_tile_02", 1.2, tint=(0.75, 0.72, 0.7, 1), rough_mul=0.7, grime=0.3),
        "brick": scanned("CITY_Brick", "brick_wall_006", 1.6, grime=0.45, hue_var=0.03),
        "concrete": scanned("CITY_Concrete", "brushed_concrete_03", 2.0, grime=0.5),
        "sidewalk": scanned("CITY_Sidewalk", "concrete_pavement_02", 3.0, grime=0.25, hue_var=0.01),
        "pavers": scanned("CITY_Pavers", "concrete_pavers_02", 2.0, grime=0.2),
        "asphalt": scanned("CITY_Asphalt", "asphalt_02", 4.0, grime=0.0, hue_var=0.005),
        "asphalt_patch": scanned("CITY_AsphaltPatch", "asphalt_04", 4.0, tint=(0.8, 0.8, 0.8, 1), grime=0.0, hue_var=0.005),
        "curb": scanned("CITY_Curb", "granite_tile_02", 0.9, tint=(0.62, 0.6, 0.58, 1), grime=0.35),
        "steel": scanned("CITY_Steel", "metal_plate", 1.0, tint=(0.35, 0.36, 0.38, 1), rough_mul=0.9, grime=0.3),
        "shutter": scanned("CITY_Shutter", "painted_metal_shutter", 1.5, grime=0.3),
        "glass": glass("CITY_Glass"),
        "glass_tint": glass("CITY_GlassTinted", (0.45, 0.58, 0.6, 1), 0.015),
        "mullion": flat("CITY_Mullion", (0.09, 0.085, 0.08, 1), 0.35, 0.9),
        "frame": flat("CITY_WindowFrame", (0.86, 0.85, 0.8, 1), 0.45, var=0.08),
        "bronze": flat("CITY_Bronze", (0.22, 0.16, 0.1, 1), 0.3, 0.95),
        "paint_white": flat("CITY_PaintWhite", (0.85, 0.84, 0.8, 1), 0.6),
        "paint_yellow": flat("CITY_PaintYellow", (0.85, 0.65, 0.12, 1), 0.6),
        "bike_green": flat("CITY_BikeLane", (0.12, 0.42, 0.24, 1), 0.7),
        "shed_green": flat("CITY_ShedGreen", (0.1, 0.3, 0.17, 1), 0.65, var=0.1),
        "black_metal": flat("CITY_BlackMetal", (0.025, 0.026, 0.028, 1), 0.45, 0.7),
        "pole_grey": flat("CITY_PoleGrey", (0.18, 0.19, 0.19, 1), 0.5, 0.6),
        "pot": scanned("CITY_Pot", "brushed_concrete_03", 0.6, tint=(0.82, 0.78, 0.7, 1), grime=0.3),
        "soil": flat("CITY_Soil", (0.06, 0.045, 0.035, 1), 0.95),
        "leaf": flat("CITY_Leaf", (0.07, 0.17, 0.05, 1), 0.6, var=0.35),
        "leaf_card": leaf_card("CITY_LeafCard"),
        "bark": flat("CITY_Bark", (0.12, 0.09, 0.07, 1), 0.9),
        "carpaint": flat("CITY_CarPaint", (0.05, 0.05, 0.06, 1), 0.25, 0.4, coat=1.0, var=6.0),
        "taxi": flat("CITY_Taxi", (0.95, 0.68, 0.05, 1), 0.25, 0.3, coat=1.0),
        "tyre": flat("CITY_Tyre", (0.02, 0.02, 0.02, 1), 0.8),
        "chrome": flat("CITY_Chrome", (0.8, 0.8, 0.82, 1), 0.08, 1.0),
        "red_lens": night_emitter("CITY_TailLight", (1.0, 0.05, 0.02, 1), day=0.5, night=6.0),
        "head_lens": night_emitter("CITY_HeadLight", (1.0, 0.95, 0.85, 1), day=0.5, night=12.0),
        "signal": night_emitter("CITY_Signal", (0.2, 1.0, 0.45, 1), day=4.0, night=10.0),
        "lamp": night_emitter("CITY_StreetLamp", (1.0, 0.82, 0.6, 1), day=0.0, night=120.0),
        "room_light": night_emitter("CITY_RoomLight", (1.0, 0.82, 0.6, 1), day=0.35, night=9.0, chance=0.62),
        "room_wall": flat("CITY_RoomWall", (0.72, 0.7, 0.66, 1), 0.8, var=0.2),
        "room_floor": flat("CITY_RoomFloor", (0.25, 0.23, 0.22, 1), 0.7, var=0.3),
        "desk": flat("CITY_Desk", (0.42, 0.33, 0.24, 1), 0.5, var=0.2),
        "blind": flat("CITY_Blind", (0.82, 0.8, 0.74, 1), 0.7),
        "sign": flat("CITY_SignGreen", (0.02, 0.32, 0.16, 1), 0.4),
        "wood_tank": flat("CITY_TankWood", (0.25, 0.17, 0.1, 1), 0.85, var=0.3),
    }
