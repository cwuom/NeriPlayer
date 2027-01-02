import io
import random
import unittest

from PIL import Image, ImageDraw

import page_picture_crops as crops


def page(size=(800, 1600), *boxes):
    picture = Image.new("RGB", size, "white")
    for box in boxes:
        ImageDraw.Draw(picture).rectangle((box[0], box[1], box[2] - 1, box[3] - 1), fill="black")
    return picture


class PagePictureCropsTest(unittest.TestCase):
    def regions(self, *boxes):
        return crops.changed_regions(page(), page((800, 1600), *boxes))

    def test_finds_the_exact_box_of_a_change(self):
        self.assertEqual([(100, 205, 161, 230)], self.regions((100, 205, 161, 230)))

    def test_finds_a_single_pixel(self):
        self.assertEqual([(799, 1599, 800, 1600)], self.regions((799, 1599, 800, 1600)))

    def test_changes_close_together_are_one_and_far_apart_are_two(self):
        self.assertEqual([(100, 100, 180, 120)], self.regions((100, 100, 120, 120), (160, 100, 180, 120)))
        self.assertEqual(2, len(self.regions((100, 100, 120, 120), (100, 900, 120, 920))))

    def test_equal_pages_and_invisible_noise_are_no_change(self):
        self.assertEqual([], self.regions())
        self.assertEqual([], crops.changed_regions(page(), Image.new("RGB", (800, 1600), (250, 250, 250))))
        self.assertIsNone(crops.changed_page(crops.encoded(page()), crops.encoded(page())))

    def test_a_small_change_keeps_enough_around_it_inside_the_page(self):
        for region in ((0, 0, 4, 4), (796, 1596, 800, 1600), (400, 800, 404, 804)):
            (left, top, right, bottom), = crops.crops([region], (800, 1600))
            self.assertEqual(crops.SMALLEST_CROP, (right - left, bottom - top))
            self.assertTrue(0 <= left <= region[0] and region[2] <= right <= 800)
            self.assertTrue(0 <= top <= region[1] and region[3] <= bottom <= 1600)

    def test_a_page_smaller_than_the_smallest_crop_is_shown_whole(self):
        self.assertEqual([(0, 0, 200, 100)], crops.crops([(10, 10, 20, 20)], (200, 100)))

    def test_many_changes_are_grouped_and_a_changed_page_is_shown_whole(self):
        spread = [(10, top, 20, top + 10) for top in range(0, 8000, 1000)]
        self.assertLessEqual(len(crops.crops(spread, (800, 8000))), crops.MOST_CROPS)
        self.assertEqual([(0, 0, 800, 1600)], crops.crops([(0, 100, 800, 1500)], (800, 1600)))

    def test_shows_both_versions_with_a_frame_around_the_change(self):
        sheet = crops.opened(crops.changed_page(crops.encoded(page()), crops.encoded(page((800, 1600), (300, 800, 340, 820)))))
        self.assertEqual((2 * 560 + crops.GUTTER, 240 + crops.LABEL_HEIGHT), sheet.size)
        frames = [sheet.crop(half).getcolors(100_000) for half in ((0, 0, 560, 274), (576, 0, 1136, 274))]
        for colors in frames:
            self.assertIn((225, 29, 72), [color for _, color in colors])

    def test_a_page_that_grew_longer_can_be_compared(self):
        longer = page((800, 2000), (100, 1900, 200, 1950))
        self.assertIsNotNone(crops.changed_page(crops.encoded(page()), crops.encoded(longer)))

    def test_pictures_stay_small_enough_for_a_comment(self):
        tall = crops.opened(crops.changed_page(crops.encoded(page((800, 6000))), crops.encoded(page((800, 6000), (0, 0, 800, 6000)))))
        self.assertTrue(tall.width <= crops.LARGEST_PICTURE[0] and tall.height <= crops.LARGEST_PICTURE[1])
        fresh = Image.open(io.BytesIO(crops.new_page(crops.encoded(page((1920, 1200))))))
        self.assertEqual(900, max(fresh.size))

    def test_a_page_that_changed_everywhere_still_has_a_frame(self):
        sheet = crops.opened(crops.changed_page(crops.encoded(page()), crops.encoded(Image.new("RGB", (800, 1600), "black"))))
        for left in (0, 800 + crops.GUTTER):
            half = sheet.crop((left, crops.LABEL_HEIGHT, left + 800, sheet.height))
            for corner in ((0, 0), (799, 0), (0, half.height - 1), (799, half.height - 1)):
                self.assertEqual((225, 29, 72), half.getpixel(corner))

    def test_even_a_picture_full_of_detail_stays_below_the_limit(self):
        noise = random.Random(1)
        pages = [crops.encoded(Image.frombytes("RGB", (800, 1600), noise.randbytes(800 * 1600 * 3))) for _ in range(2)]
        for picture in (crops.changed_page(*pages), crops.new_page(pages[0])):
            self.assertLessEqual(len(picture), crops.LARGEST_FILE)


if __name__ == "__main__":
    unittest.main()
