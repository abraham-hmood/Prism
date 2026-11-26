import json, os, sys, urllib.request
TEX = ["asphalt_02", "asphalt_04", "concrete_pavement_02", "concrete_pavers_02", "large_sandstone_blocks_01", "granite_tile_02",
       "brick_wall_006", "brushed_concrete_03", "metal_plate", "painted_metal_shutter", "plastered_stone_wall"]
HDRI = ["wide_street_01", "urban_street_01", "modern_evening_street", "modern_buildings_night"]
MAPS = {"Diffuse": "diff", "nor_gl": "nor", "Rough": "rough", "Displacement": "disp", "AO": "ao", "arm": "arm"}
def get(url, path):
    if os.path.exists(path): return
    req = urllib.request.Request(url, headers={"User-Agent": "prism-city-fetch"})
    with urllib.request.urlopen(req, timeout=120) as r, open(path, "wb") as f: f.write(r.read())
for t in TEX:
    files = json.load(urllib.request.urlopen(urllib.request.Request(f"https://api.polyhaven.com/files/{t}", headers={"User-Agent": "prism-city-fetch"})))
    for key, short in MAPS.items():
        if key not in files: continue
        res = files[key].get("2k") or files[key].get("1k")
        fmt = res.get("jpg") or res.get("png")
        if not fmt: continue
        get(fmt["url"], f"tex/{t}_{short}.{fmt['url'].rsplit('.',1)[1]}")
    print("tex", t, flush=True)
for h in HDRI:
    files = json.load(urllib.request.urlopen(urllib.request.Request(f"https://api.polyhaven.com/files/{h}", headers={"User-Agent": "prism-city-fetch"})))
    get(files["hdri"]["2k"]["hdr"]["url"], f"hdri/{h}_2k.hdr")
    print("hdri", h, flush=True)
