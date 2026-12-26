"""Contact sheet of pictures: sheet.py <out.jpg> <columns> <width of one> <picture>..."""
import sys

from PIL import Image, ImageDraw

out, cols, width, files = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), sys.argv[4:]
pictures = [Image.open(name).convert("RGB") for name in files]
height = width * pictures[0].height // pictures[0].width
page = Image.new("RGB", (cols * width, (len(files) + cols - 1) // cols * height))
for i, (picture, name) in enumerate(zip(pictures, files)):
    picture = picture.resize((width, height))
    ImageDraw.Draw(picture).text((6, height - 16), name.rsplit("/", 1)[-1][:-4], fill=(255, 255, 0))
    page.paste(picture, (i % cols * width, i // cols * height))
page.save(out, quality=85)
