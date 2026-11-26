"""
Light, cameras and rendering for the procedural city (Blender, Cycles).

    import city_scene as cs
    cs.mood("day")      # Daylight Plaza: late-afternoon sun, a bright street HDRI, rooms mostly dark
    cs.mood("dusk")     # Dusk Glass-Canyon: an evening street HDRI, no sun, lit offices, lamps, head and tail lights
    cs.camera("street", x, y)       # 1.6 m eye height looking down the avenue
    cs.camera("elevated", x, y)     # 35 m up, angled down across the block
    cs.render(path, samples=64)     # Cycles (GPU when there is one), denoised

The mood sets the "CityNight" node group's value, which every night-lit material reads (city_mat.night_emitter): one
switch takes the whole city from day to dusk.
"""
import math
import os

import bpy
from mathutils import Vector

import city_mat

HDRI = os.environ.get("CITY_HDRI", r"F:\AetherDrape\city\hdri")
MOODS = {
    "day": dict(hdri="wide_street_01_2k.hdr", strength=1.0, sun=4.5, sun_elev=28, sun_az=235, night=0.0, exposure=0.0, sun_colour=(1.0, 0.86, 0.68)),
    # Twilight: the sky does little of the lighting; the city's own lights -- offices, shops, lamps, cars -- do.
    "dusk": dict(hdri="modern_evening_street_2k.hdr", strength=0.07, sun=0.0, sun_elev=4, sun_az=250, night=1.0, exposure=1.2, sun_colour=(1.0, 0.6, 0.35)),
}


def mood(name):
    m = MOODS[name]
    sc = bpy.context.scene
    world = bpy.data.worlds.get("CityWorld") or bpy.data.worlds.new("CityWorld")
    sc.world = world
    world.use_nodes = True
    nt = world.node_tree
    for n in list(nt.nodes):
        nt.nodes.remove(n)
    env = nt.nodes.new("ShaderNodeTexEnvironment")
    env.image = bpy.data.images.load(os.path.join(HDRI, m["hdri"]), check_existing=True)
    bg = nt.nodes.new("ShaderNodeBackground"); bg.inputs["Strength"].default_value = m["strength"]
    out = nt.nodes.new("ShaderNodeOutputWorld")
    mp = nt.nodes.new("ShaderNodeMapping"); tc = nt.nodes.new("ShaderNodeTexCoord")
    mp.inputs["Rotation"].default_value[2] = math.radians(m["sun_az"] - 180)
    nt.links.new(tc.outputs["Generated"], mp.inputs["Vector"]); nt.links.new(mp.outputs[0], env.inputs["Vector"])
    nt.links.new(env.outputs[0], bg.inputs[0]); nt.links.new(bg.outputs[0], out.inputs[0])
    sun = bpy.data.objects.get("CITY_Sun")
    if not sun:
        sun = bpy.data.objects.new("CITY_Sun", bpy.data.lights.new("CITY_Sun", "SUN"))
        bpy.data.collections["03_LIGHTING_ENV"].objects.link(sun)
    sun.data.energy = m["sun"]
    sun.data.color = m["sun_colour"]
    sun.data.angle = math.radians(0.6)
    sun.rotation_euler = (math.radians(90 - m["sun_elev"]), 0, math.radians(m["sun_az"]))
    sun.hide_render = m["sun"] <= 0
    city_mat.set_night(m["night"])
    sc.view_settings.exposure = m["exposure"]
    try:
        sc.view_settings.view_transform = "AgX"
        sc.view_settings.look = "AgX - Medium High Contrast"
    except TypeError:
        pass
    return m


def camera(kind, x=0.0, y=0.0):
    sc = bpy.context.scene
    name = "CAM_" + kind
    cam = bpy.data.objects.get(name)
    if not cam:
        cam = bpy.data.objects.new(name, bpy.data.cameras.new(name))
        bpy.data.collections["04_CAMERAS"].objects.link(cam)
    if kind == "street":
        # On the sidewalk at the avenue's edge, eye height, looking north up the avenue.
        cam.location = Vector((x, y, 1.65))
        target = Vector((x - 6.0, y + 120.0, 14.0))
        cam.data.lens = 24
    else:
        cam.location = Vector((x, y, 38.0))
        target = Vector((x + 70.0, y + 90.0, 6.0))
        cam.data.lens = 28
    d = target - cam.location
    cam.rotation_euler = d.to_track_quat("-Z", "Y").to_euler()
    cam.data.clip_end = 3000
    sc.camera = cam
    return cam


def render(path, samples=64, width=1600, height=900):
    sc = bpy.context.scene
    try:
        sc.render.engine = "CYCLES"
    except TypeError:
        pass
    prefs = bpy.context.preferences.addons.get("cycles")
    if prefs:
        cp = prefs.preferences
        for backend in ("OPTIX", "CUDA", "HIP", "METAL", "ONEAPI"):
            try:
                cp.compute_device_type = backend
                cp.get_devices()
                if any(d.type == backend for d in cp.devices):
                    for d in cp.devices:
                        d.use = d.type == backend
                    sc.cycles.device = "GPU"
                    break
            except TypeError:
                continue
    sc.cycles.samples = samples
    sc.cycles.use_denoising = True
    sc.cycles.max_bounces = 6
    sc.cycles.transparent_max_bounces = 12
    sc.render.resolution_x, sc.render.resolution_y = width, height
    sc.render.resolution_percentage = 100
    sc.render.filepath = path
    sc.render.image_settings.file_format = "PNG"
    bpy.ops.render.render(write_still=True)
    return path
