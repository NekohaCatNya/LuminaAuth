import os

from fontTools import subset

SRC = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "app/src/main/res/font")
WEIGHTS = ["misans_regular.ttf", "misans_medium.ttf", "misans_semibold.ttf", "misans_bold.ttf"]

ucs = set()

# ASCII 可打印字符
ucs.update(range(0x20, 0x7F))
# Latin-1 补充（° ± ² 等常用符号）
ucs.update(range(0xA0, 0x100))
# 常用标点、破折号、省略号、引号
ucs.update(range(0x2000, 0x206F))
# 上标下标、货币符号（₽ 等排除无妨）
ucs.update(range(0x2070, 0x209F))
ucs.update(range(0x20A0, 0x20C0))
# 箭头、数学运算符（≤ ≥ ≠ ≈ ∞ 等）
ucs.update(range(0x2190, 0x21FF))
ucs.update(range(0x2200, 0x22FF))
# 几何图形（● ○ ■ □ ◆ ◇ ▲ △）
ucs.update(range(0x25A0, 0x2600))
# 杂项符号（★ ☆ ✓ ✔ ✕）
ucs.update(range(0x2600, 0x27C0))
# CJK 标点与全角符号
ucs.update(range(0x3000, 0x3040))
ucs.update(range(0xFF00, 0xFFF0))
# 摄氏度、欧姆等
ucs.update([0x2103, 0x2109, 0x2126])

# GB2312 全部汉字与符号（日常中文正文覆盖范围）
for b1 in range(0xA1, 0xF8):
    for b2 in range(0xA1, 0xFF):
        try:
            ch = bytes([b1, b2]).decode("gb2312")
        except UnicodeDecodeError:
            continue
        if len(ch) == 1:
            ucs.add(ord(ch))

print("target unicodes:", len(ucs))

for name in WEIGHTS:
    path = os.path.join(SRC, name)
    opts = subset.Options()
    opts.layout_features = ["*"]
    opts.name_IDs = ["*"]
    opts.name_legacy = True
    opts.name_languages = ["*"]
    opts.notdef_outline = True
    opts.glyph_names = False
    opts.hinting = True
    opts.desubroutinize = False
    opts.recalc_bounds = True
    font = subset.load_font(path, opts)
    before = os.path.getsize(path)
    sub = subset.Subsetter(options=opts)
    sub.populate(unicodes=ucs)
    sub.subset(font)
    tmp = path + ".tmp"
    subset.save_font(font, tmp, opts)
    os.replace(tmp, path)
    font.close()
    after = os.path.getsize(path)
    print(f"{name}: {before/1048576:.2f} MB -> {after/1048576:.2f} MB")
