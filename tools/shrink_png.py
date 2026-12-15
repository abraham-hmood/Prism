import sys
from PIL import Image

src, dst = sys.argv[1], sys.argv[2]
max_w = int(sys.argv[3]) if len(sys.argv) > 3 else 720
img = Image.open(src).convert("RGB")
if img.width > max_w:
    h = round(img.height * max_w / img.width)
    img = img.resize((max_w, h), Image.LANCZOS)
img.save(dst, "PNG", optimize=True)
print(dst, img.size)
