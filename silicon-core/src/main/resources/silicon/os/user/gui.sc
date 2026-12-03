// gui: a small desktop on the framebuffer. Draws a desktop, a task bar and a window with text,
// and a mouse cursor that follows the mouse. Typed keys appear in the window, dragging the title
// bar moves the window, and ESC or the close box quits. Compiled together with user/font.sc.

const uint DESKTOP = 0x003A6EA5;
const uint BAR = 0x00C0C0C0;
const uint TITLE = 0x00000080;
const uint TITLE_TEXT = 0x00FFFFFF;
const uint CLIENT = 0x00E0E0E0;
const uint TEXT = 0x00000000;
const uint BORDER = 0x00303030;
const uint CLOSE = 0x00C03030;
const int WIN_W = 200;
const int WIN_H = 110;
const int TITLE_H = 12;
const int BAR_H = 12;

uint* px;          // pixels of page 0
int W;
int H;
int win_x = 50;
int win_y = 40;
int mouse_x;
int mouse_y;
int mouse_buttons;
bool dragging;
int drag_dx;
int drag_dy;
char typed[32];
int typed_len;
int events_seen;

// ---- drawing ----

void fill(int x, int y, int w, int h, uint color) {
    if (x < 0) { w += x; x = 0; }
    if (y < 0) { h += y; y = 0; }
    if (x + w > W) w = W - x;
    if (y + h > H) h = H - y;
    for (int j = 0; j < h; j++) {
        uint* row = px + (y + j) * W + x;
        for (int i = 0; i < w; i++) row[i] = color;
    }
}

void draw_char(int x, int y, char c, uint color) {
    if (c < 32 || c > 126) c = '?';
    char* glyph = font5x7 + (c - 32) * 7;
    for (int r = 0; r < 7; r++) {
        int yy = y + r;
        if (yy < 0 || yy >= H) continue;
        for (int k = 0; k < 5; k++) {
            int xx = x + k;
            if ((glyph[r] >> (4 - k)) & 1) if (xx >= 0 && xx < W) px[yy * W + xx] = color;
        }
    }
}

void draw_text(int x, int y, const char* s, uint color) {
    for (; *s; s++) {
        draw_char(x, y, *s, color);
        x += 6;
    }
}

// ---- mouse cursor with save-under ----

const char* arrow[11] = {
    "X......", "XX.....", "X#X....", "X##X...", "X###X..", "X####X.",
    "X#####X", "X##XXXX", "X#X....", "XX.....", "X......",
};
uint under[77];
bool cursor_on;
int cursor_x;
int cursor_y;

void cursor_show() {
    cursor_x = mouse_x;
    cursor_y = mouse_y;
    for (int r = 0; r < 11; r++) {
        for (int k = 0; k < 7; k++) {
            int x = cursor_x + k, y = cursor_y + r;
            if (x >= W || y >= H) continue;
            under[r * 7 + k] = px[y * W + x];
            char a = arrow[r][k];
            if (a == 'X') px[y * W + x] = 0x00000000;
            else if (a == '#') px[y * W + x] = 0x00FFFFFF;
        }
    }
    cursor_on = true;
}

void cursor_hide() {
    if (!cursor_on) return;
    for (int r = 0; r < 11; r++) {
        for (int k = 0; k < 7; k++) {
            int x = cursor_x + k, y = cursor_y + r;
            if (x < W && y < H) px[y * W + x] = under[r * 7 + k];
        }
    }
    cursor_on = false;
}

// ---- desktop and window ----

char line_buf[48];

void draw_status() {
    int cx = win_x + 6, cy = win_y + TITLE_H + 50;
    fill(cx, cy, WIN_W - 12, 30, CLIENT);
    draw_text(cx, cy, "Typed:", TEXT);
    draw_text(cx + 42, cy, typed, 0x00006000);
    fmt_utoa((uint)mouse_x, 10, line_buf);
    draw_text(cx, cy + 10, "Mouse:", TEXT);
    draw_text(cx + 42, cy + 10, line_buf, TEXT);
    fmt_utoa((uint)mouse_y, 10, line_buf);
    draw_text(cx + 72, cy + 10, line_buf, TEXT);
    draw_text(cx + 102, cy + 10, (mouse_buttons & 1) ? "[L]" : "[ ]", TEXT);
    fmt_utoa((uint)events_seen, 10, line_buf);
    draw_text(cx, cy + 20, "Events:", TEXT);
    draw_text(cx + 48, cy + 20, line_buf, TEXT);
}

void draw_window() {
    fill(win_x - 1, win_y - 1, WIN_W + 2, WIN_H + 2, BORDER);
    fill(win_x, win_y, WIN_W, TITLE_H, TITLE);
    draw_text(win_x + 4, win_y + 3, "Welcome to SiliconOS", TITLE_TEXT);
    fill(win_x + WIN_W - 11, win_y + 2, 9, 8, CLOSE);
    draw_char(win_x + WIN_W - 9, win_y + 3, 'x', TITLE_TEXT);
    fill(win_x, win_y + TITLE_H, WIN_W, WIN_H - TITLE_H, CLIENT);
    int cx = win_x + 6, cy = win_y + TITLE_H + 6;
    draw_text(cx, cy, "A tiny desktop running in", TEXT);
    draw_text(cx, cy + 10, "user mode on SiliconOS.", TEXT);
    draw_text(cx, cy + 24, "Drag the title bar, type,", TEXT);
    draw_text(cx, cy + 34, "ESC or [x] to quit.", TEXT);
    draw_status();
}

void draw_desktop() {
    fill(0, 0, W, H - BAR_H, DESKTOP);
    fill(0, H - BAR_H, W, BAR_H, BAR);
    fill(0, H - BAR_H, W, 1, 0x00FFFFFF);
    draw_text(4, H - BAR_H + 3, "SiliconOS", TEXT);
    draw_window();
}

bool in_rect(int x, int y, int rx, int ry, int rw, int rh) { return x >= rx && y >= ry && x < rx + rw && y < ry + rh; }

// ---- events ----

// Returns false when the program should quit.
bool on_mouse(uint ev) {
    int x = (int)(ev & 0xFFF), y = (int)((ev >> 12) & 0xFFF), b = (int)((ev >> 24) & 7);
    bool pressed = (b & 1) && !(mouse_buttons & 1);
    bool released = !(b & 1) && (mouse_buttons & 1);
    mouse_x = x;
    mouse_y = y;
    mouse_buttons = b;
    cursor_hide();
    if (pressed && in_rect(x, y, win_x + WIN_W - 11, win_y + 2, 9, 8)) return false;
    if (pressed && in_rect(x, y, win_x, win_y, WIN_W, TITLE_H)) {
        dragging = true;
        drag_dx = x - win_x;
        drag_dy = y - win_y;
    }
    if (released) dragging = false;
    if (dragging && (x - drag_dx != win_x || y - drag_dy != win_y)) {
        win_x = x - drag_dx;
        win_y = y - drag_dy;
        if (win_y < 0) win_y = 0;
        draw_desktop();
    } else {
        draw_status();
    }
    cursor_show();
    return true;
}

bool on_key(uint ev) {
    uint code = ev & 0xFF;
    if (ev & 0x100) return true; // key release
    if (code == 0x1B) return false;
    if (code == 0x08 || code == 0x7F) {
        if (typed_len > 0) typed[--typed_len] = 0;
    } else if (code >= 32 && code < 127 && typed_len < 26) {
        typed[typed_len++] = (char)code;
        typed[typed_len] = 0;
    }
    cursor_hide();
    draw_status();
    cursor_show();
    return true;
}

int main(int argc, char** argv) {
    uint* regs = fb_map();
    if ((int)regs < 0) {
        printf("gui: cannot map the framebuffer: %s\n", strerror((int)regs));
        return 1;
    }
    W = (int)regs[0];
    H = (int)regs[1];
    px = regs + 0x1000 / 4;
    regs[5] = 0; // show page 0
    mouse_x = W / 2;
    mouse_y = H / 2;
    draw_desktop();
    cursor_show();
    printf("gui: ready (%dx%d), press ESC in the window to quit\n", W, H);
    while (1) {
        int ev = input_event(1);
        if (ev <= 0) continue;
        events_seen++;
        bool go = (ev & 0x40000000) ? on_mouse((uint)ev) : on_key((uint)ev);
        if (!go) break;
    }
    fill(0, 0, W, H, 0x00202040);
    printf("gui: bye\n");
    return 0;
}
