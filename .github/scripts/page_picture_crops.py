"""Cut out what changed on a page and put both versions next to each other, for the comment on the pull request."""

import io

from PIL import Image, ImageChops, ImageDraw, ImageFont

from page_picture_comment import LARGEST_FILE


CELL = 24
# Changes closer than this many cells belong together
GAP = 2
CONTEXT = 48
SMALLEST_CROP = (560, 240)
MOST_CROPS = 3
SIDE_BY_SIDE_WIDTH = 1000
LARGEST_PICTURE = (1700, 2400)
NEW_PAGE = (900, 900)
NOISE = 8
GUTTER = 16
LABEL_HEIGHT = 34
PAPER, INK, FRAME = "white", "#52525b", "#e11d48"


def opened(content):
    return Image.open(io.BytesIO(content)).convert("RGB")


def encoded(picture):
    output = io.BytesIO()
    picture.save(output, "PNG", optimize=True)
    return output.getvalue()


def small_enough(picture, size):
    """One picture that is too large would keep the whole comment from being written."""
    picture.thumbnail(size)
    while len(content := encoded(picture)) > LARGEST_FILE:
        picture = picture.resize((picture.width * 3 // 4, picture.height * 3 // 4))
    return content


def same_size(first, second):
    """A page that grew longer is compared with empty space."""
    size = max(first.width, second.width), max(first.height, second.height)

    def padded(picture):
        canvas = Image.new("RGB", size, PAPER)
        canvas.paste(picture)
        return canvas

    return padded(first), padded(second)


def union(first, second):
    return min(first[0], second[0]), min(first[1], second[1]), max(first[2], second[2]), max(first[3], second[3])


def touching(first, second):
    return first[0] < second[2] and second[0] < first[2] and first[1] < second[3] and second[1] < first[3]


def merged(boxes):
    """Join boxes until none of them overlap."""
    result = []
    for box in boxes:
        while (other := next((one for one in result if touching(one, box)), None)) is not None:
            result.remove(other)
            box = union(box, other)
        result.append(box)
    return sorted(result, key=lambda box: (box[1], box[0]))


def changed_cells(before, after):
    red, green, blue = ImageChops.difference(before, after).split()
    mask = ImageChops.lighter(ImageChops.lighter(red, green), blue).point(lambda value: 255 if value > NOISE else 0)
    cells = {}
    whole = mask.getbbox()
    if whole is None:
        return cells
    for row in range(whole[1] // CELL, (whole[3] - 1) // CELL + 1):
        for column in range(whole[0] // CELL, (whole[2] - 1) // CELL + 1):
            left, top = column * CELL, row * CELL
            box = mask.crop((left, top, left + CELL, top + CELL)).getbbox()
            if box:
                cells[column, row] = left + box[0], top + box[1], left + box[2], top + box[3]
    return cells


def changed_regions(before, after):
    """The boxes around what differs; changes that lie close together share one."""
    cells = changed_cells(before, after)
    regions = []
    while cells:
        start, box = cells.popitem()
        waiting = [start]
        while waiting:
            column, row = waiting.pop()
            for x in range(column - GAP, column + GAP + 1):
                for y in range(row - GAP, row + GAP + 1):
                    if (x, y) in cells:
                        box = union(box, cells.pop((x, y)))
                        waiting.append((x, y))
        regions.append(box)
    return merged(regions)


def widened(start, end, smallest, limit):
    start, end = start - CONTEXT, end + CONTEXT
    missing = max(0, smallest - (end - start))
    start, end = start - missing // 2, end + missing - missing // 2
    if start < 0:
        start, end = 0, end - start
    if end > limit:
        start, end = start - (end - limit), limit
    return max(0, start), end


def crops(regions, size):
    """What to show around the changes: enough to recognise the place, the whole page if most of it changed."""
    boxes = []
    for left, top, right, bottom in regions:
        x = widened(left, right, SMALLEST_CROP[0], size[0])
        y = widened(top, bottom, SMALLEST_CROP[1], size[1])
        boxes.append((x[0], y[0], x[1], y[1]))
    boxes = merged(boxes)
    while len(boxes) > MOST_CROPS:
        # The two that waste the least space become one
        pairs = [(first, second) for index, first in enumerate(boxes) for second in boxes[index + 1:]]
        first, second = min(pairs, key=lambda pair: area(union(*pair)) - area(pair[0]) - area(pair[1]))
        boxes = merged([box for box in boxes if box not in (first, second)] + [union(first, second)])
    if sum(map(area, boxes)) * 10 > size[0] * size[1] * 7:
        return [(0, 0, *size)]
    return boxes


def area(box):
    return (box[2] - box[0]) * (box[3] - box[1])


def framed(page, crop, regions):
    picture = page.crop(crop)
    draw = ImageDraw.Draw(picture)
    for region in regions:
        if touching(region, crop):
            draw.rectangle((
                max(0, region[0] - crop[0] - 6), max(0, region[1] - crop[1] - 6),
                min(picture.width - 1, region[2] - crop[0] + 5), min(picture.height - 1, region[3] - crop[1] + 5),
            ), outline=FRAME, width=4)
    return picture


def labelled(picture, text):
    sheet = Image.new("RGB", (picture.width, picture.height + LABEL_HEIGHT), PAPER)
    ImageDraw.Draw(sheet).text((4, 4), text, fill=INK, font=ImageFont.load_default(size=22))
    sheet.paste(picture, (0, LABEL_HEIGHT))
    return sheet


def joined(pictures, across):
    gaps = GUTTER * (len(pictures) - 1)
    if across:
        size = sum(picture.width for picture in pictures) + gaps, max(picture.height for picture in pictures)
    else:
        size = max(picture.width for picture in pictures), sum(picture.height for picture in pictures) + gaps
    sheet, position = Image.new("RGB", size, PAPER), 0
    for picture in pictures:
        sheet.paste(picture, (position, 0) if across else (0, position))
        position += (picture.width if across else picture.height) + GUTTER
    return sheet


def changed_page(before, after):
    """Both versions of every changed part, or None if nobody could see the difference."""
    before, after = same_size(opened(before), opened(after))
    regions = changed_regions(before, after)
    if not regions:
        return None
    rows = []
    for crop in crops(regions, after.size):
        pair = [labelled(framed(page, crop, regions), text) for page, text in ((before, "Before"), (after, "After"))]
        rows.append(joined(pair, across=crop[2] - crop[0] <= SIDE_BY_SIDE_WIDTH))
    return small_enough(joined(rows, across=False), LARGEST_PICTURE)


def new_page(content):
    return small_enough(opened(content), NEW_PAGE)
