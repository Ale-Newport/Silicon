// SiliconOS kernel: DMA disk driver and the SFS file system (see os/SfsImage.java for the layout).
//
// The driver issues one request at a time and polls STATUS until the transfer completes (the
// completion interrupt is not used). The superblock and the whole directory are cached in kernel
// memory and written through on every change. Files are contiguous: a file can grow only while it
// is the last one on the disk; truncating or first writing an empty file moves it to the end.
// Freed space is not reused.

uint sector_buf[128];       // one sector, word aligned for DMA
uint sb_total;
uint sb_dir_sectors;
uint sb_next_free;
struct dirent_disk* dir;   // cached directory
int dir_entries;

int disk_io(int cmd, uint sector, uint count, uint pa) {
    volatile uint* d = (volatile uint*)DISK_BASE;
    d[1] = sector;
    d[2] = count;
    d[3] = pa;
    d[4] = (uint)cmd;
    while (d[5] == 1) { }
    uint status = d[5];
    d[5] = 0;
    return status == 2 ? 0 : -EIO;
}

int disk_read(uint sector, void* buf) { return disk_io(1, sector, 1, (uint)buf); }
int disk_write(uint sector, void* buf) { return disk_io(2, sector, 1, (uint)buf); }

void fs_init() {
    if (disk_read(0, sector_buf) != 0 || sector_buf[0] != 0x31534653) panic("fs: no SFS file system");
    sb_total = sector_buf[2];
    sb_dir_sectors = sector_buf[3];
    sb_next_free = sector_buf[7];
    if (sb_dir_sectors == 0 || sb_dir_sectors > 64 || sb_next_free > sb_total) panic("fs: bad superblock");
    dir_entries = (int)sb_dir_sectors * 8;
    dir = kmalloc(sb_dir_sectors * 512);
    if (dir == null) panic("fs: out of memory");
    for (uint s = 0; s < sb_dir_sectors; s++)
        if (disk_read(1 + s, (char*)dir + s * 512) != 0) panic("fs: cannot read the directory");
    // Never trust the disk: clamp entries that point outside it.
    for (int i = 0; i < dir_entries; i++) {
        dir[i].name[47] = 0;
        if (dir[i].name[0] != 0 && (dir[i].start > sb_total || dir[i].size > (sb_total - dir[i].start) * 512)) dir[i].name[0] = 0;
    }
}

int fs_sync_entry(int ino) {
    int s = ino / 8;
    return disk_write(1 + (uint)s, (char*)dir + s * 512);
}

int fs_sync_super() {
    if (disk_read(0, sector_buf) != 0) return -EIO;
    sector_buf[7] = sb_next_free;
    return disk_write(0, sector_buf);
}

int fs_lookup(const char* name) {
    if (name[0] == 0) return -ENOENT;
    for (int i = 0; i < dir_entries; i++)
        if (dir[i].name[0] != 0 && strcmp(dir[i].name, name) == 0) return i;
    return -ENOENT;
}

int fs_create(const char* name) {
    uint len = strlen(name);
    if (len == 0) return -ENOENT;
    if (len > (uint)NAME_MAX) return -ENAMETOOLONG;
    for (int i = 0; i < dir_entries; i++) {
        if (dir[i].name[0] != 0) continue;
        memset(&dir[i], 0, sizeof(struct dirent_disk));
        strcpy(dir[i].name, name);
        dir[i].start = sb_next_free;
        if (fs_sync_entry(i) != 0) return -EIO;
        return i;
    }
    return -ENOSPC;
}

uint sectors_of(uint bytes) { return (bytes + 511) / 512; }

int fs_read(int ino, uint off, char* dst, uint n) {
    struct dirent_disk* e = &dir[ino];
    if (off >= e->size) return 0;
    if (n > e->size - off) n = e->size - off;
    uint done = 0;
    while (done < n) {
        uint pos = off + done;
        if (disk_read(e->start + pos / 512, sector_buf) != 0) return -EIO;
        uint in = pos % 512;
        uint chunk = 512 - in;
        if (chunk > n - done) chunk = n - done;
        memcpy(dst + done, (char*)sector_buf + in, chunk);
        done += chunk;
    }
    return (int)done;
}

int fs_truncate(int ino) {
    dir[ino].size = 0;
    dir[ino].start = sb_next_free;
    return fs_sync_entry(ino);
}

int fs_write(int ino, uint off, const char* src, uint n) {
    struct dirent_disk* e = &dir[ino];
    if (n == 0) return 0;
    if (off > e->size) return -EINVAL;
    uint end = off + n;
    if (end < off || end > 0x01000000) return -ENOSPC;
    if (sectors_of(end) > sectors_of(e->size)) {
        // Growing: only the last file on the disk can grow; an empty file moves to the end first.
        if (e->size == 0) e->start = sb_next_free;
        else if (e->start + sectors_of(e->size) != sb_next_free) return -ENOSPC;
        if (e->start + sectors_of(end) > sb_total) return -ENOSPC;
        sb_next_free = e->start + sectors_of(end);
        if (fs_sync_super() != 0) return -EIO;
    }
    uint done = 0;
    while (done < n) {
        uint pos = off + done;
        uint sector = e->start + pos / 512;
        uint in = pos % 512;
        uint chunk = 512 - in;
        if (chunk > n - done) chunk = n - done;
        if (chunk < 512 && disk_read(sector, sector_buf) != 0) return -EIO;
        memcpy((char*)sector_buf + in, src + done, chunk);
        if (disk_write(sector, sector_buf) != 0) return -EIO;
        done += chunk;
    }
    if (end > e->size) {
        e->size = end;
        if (fs_sync_entry(ino) != 0) return -EIO;
    }
    return (int)n;
}

int fs_unlink(int ino) {
    dir[ino].name[0] = 0;
    return fs_sync_entry(ino);
}

// The n-th existing directory entry (0-based), or -1.
int fs_nth(int n) {
    for (int i = 0; i < dir_entries; i++) {
        if (dir[i].name[0] == 0) continue;
        if (n == 0) return i;
        n--;
    }
    return -1;
}
