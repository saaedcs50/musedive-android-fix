// Separate translation units keep the portrait palette from tinting live frames.
#define muse_pixel_render live_render
#define muse_pixel_accent live_accent
#define muse_pixel_working_accent live_working_accent
#define muse_pixel_cell_rgb565 live_cell
#define muse_pixel_set_size live_set_size
#define muse_pixel_scale live_scale
#define muse_pixel_set_background live_set_background
#include "muse_pixel.c"

// Palette identity preserves black details even when RGB565 matches the background.
int live_background(int x, int y) {
    return get_px(x, y) == C_BG;
}
