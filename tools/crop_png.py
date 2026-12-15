import sys
from PIL import Image

src, dst = sys.argv[1], sys.argv[2]
x, y, w, h = (int(v) for v in sys.argv[3:7])
scale = float(sys.argv[7]) if len(sys.argv) > 7 else 2.0

img = Image.open(src).convert("RGB")
crop = img.crop((x, y, x + w, y + h))
if scale != 1.0:
    crop = crop.resize((int(w * scale), int(h * scale)), Image.NEAREST)
crop.save(dst, "PNG")
print(dst, crop.size)
