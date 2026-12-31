/* Opens the first entry of a password-protected zip with libarchive and writes its bytes to a file.
 * Used by .github/workflows/ios-libarchive.yml against the same sources and flags the iPhone build uses.
 * Usage: zipcrypt-test <zip> <password> <output>   Exit 0 only when the whole entry was read. */
#include <archive.h>
#include <archive_entry.h>
#include <stdio.h>

int main(int argc, char **argv) {
    if (argc != 4) {
        fprintf(stderr, "usage: %s zip password output\n", argv[0]);
        return 2;
    }
    struct archive *a = archive_read_new();
    archive_read_support_format_zip(a);
    archive_read_add_passphrase(a, argv[2]);
    if (archive_read_open_filename(a, argv[1], 65536) != ARCHIVE_OK) {
        fprintf(stderr, "open: %s\n", archive_error_string(a));
        return 1;
    }
    struct archive_entry *entry;
    if (archive_read_next_header(a, &entry) != ARCHIVE_OK) {
        fprintf(stderr, "header: %s\n", archive_error_string(a));
        return 1;
    }
    printf("entry %s encrypted=%d\n", archive_entry_pathname(entry), archive_entry_is_data_encrypted(entry));
    FILE *out = fopen(argv[3], "wb");
    if (!out) return 1;
    char buffer[65536];
    la_ssize_t n;
    long total = 0;
    while ((n = archive_read_data(a, buffer, sizeof buffer)) > 0) {
        fwrite(buffer, 1, (size_t)n, out);
        total += (long)n;
    }
    fclose(out);
    if (n < 0) {
        fprintf(stderr, "read: %s\n", archive_error_string(a));
        return 1;
    }
    printf("read %ld bytes\n", total);
    archive_read_free(a);
    return 0;
}
