/* Arkham Asylum's UE3 object system, read from the host: the name table, the object array and the
 * reflection layout (header and property offsets), all found at runtime from known names and objects
 * instead of hard-coded addresses and offsets. Read only on the game thread while it owns the machine.
 *
 * Diagnosis: userdata/objprobe.txt, one command per line, re-read when the file changes:
 *   props <Class>               the class's properties with offsets and types (once)
 *   find <Class>                live instances of the class or its subclasses (once)
 *   watch <Class> <prop> ...    the listed properties of every live instance, logged when they change
 */
#include "host.h"
#include "asylum_objects.h"
#include "input.h"
#include <stdio.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <time.h>

/* ShippingPC-BmGame.exe's .data section (its virtual size: the zero-filled tail holds the engine's tables). */
#define DATA_START 0x025D4000u
#define DATA_END 0x027D4E98u

static struct {
    uint32_t gnames;           /* TArray<FNameEntry*>: FName's table, found by discover_names */
    uint32_t text, flags;      /* FNameEntry: its characters, and the word whose bit 0 says UTF-16 */
    int state;                 /* 0 not yet, 1 ready, -1 failed for good */
    unsigned attempts;
    uint32_t objects, count;   /* GObjObjects data and count (refreshed on each use) */
    uint32_t array;            /* address of the GObjObjects TArray */
    uint32_t index, name, cls, outer;               /* UObject header */
    uint32_t next, super, children, offset, mask;   /* UField::Next, UStruct, UProperty, UBoolProperty */
    uint32_t class_class;
} ob;

static int rd32(uint32_t address, uint32_t *value)
{
    if (address < 0x10000u || address > UINT32_MAX - 3 || !void_vm_readable(address, 4)) return 0;
    *value = MEM32(address);
    return 1;
}

static uint32_t at(uint32_t address)
{
    uint32_t value = 0;
    (void)rd32(address, &value);
    return value;
}

/* The entry's characters: UTF-16 when bit 0 of its index word is set, else ANSI. */
int ob_name_text(uint32_t index, char *out, size_t size)
{
    uint32_t table, count, entry, flags = 0;
    if (!size) return 0;
    out[0] = 0;
    if (!ob.gnames || !rd32(ob.gnames, &table) || !rd32(ob.gnames + 4, &count) || index >= count ||
        !rd32(table + index * 4, &entry) || !entry || (ob.flags && !rd32(entry + ob.flags, &flags))) return 0;
    size_t n = 0;
    for (; n + 1 < size && n < 128; ++n) {
        uint32_t address = entry + ob.text + (uint32_t)n * ((flags & 1) ? 2u : 1u);
        if (!void_vm_readable(address, 2)) break;
        unsigned c = (flags & 1) ? MEM16(address) : MEM8(address);
        if (!c) break;
        out[n] = c < 128 ? (char)c : '?';
    }
    out[n] = 0;
    return n > 0;
}

static int name_is(uint32_t index, const char *expected)
{
    char text[130];
    return ob_name_text(index, text, sizeof text) && !strcmp(text, expected);
}

/* An object pointer: in the object array at its own index. */
static int is_object(uint32_t object)
{
    uint32_t index, slot;
    return object && rd32(object + ob.index, &index) && index < ob.count &&
        rd32(ob.objects + index * 4, &slot) && slot == object;
}

int ob_object_name(uint32_t object, char *out, size_t size)
{
    return ob.state == 1 && is_object(object) && ob_name_text(at(object + ob.name), out, size);
}

int ob_name_of(uint32_t object, const char *expected)
{
    return ob.state == 1 && is_object(object) && name_is(at(object + ob.name), expected);
}

uint32_t ob_class(uint32_t object) { return ob.state == 1 && is_object(object) ? at(object + ob.cls) : 0; }
uint32_t ob_outer(uint32_t object) { return ob.state == 1 && is_object(object) ? at(object + ob.outer) : 0; }

int ob_is_a(uint32_t cls, const char *expected)
{
    for (unsigned depth = 0; cls && depth < 64; ++depth) {
        if (ob_name_of(cls, expected)) return 1;
        uint32_t next = at(cls + ob.super);
        if (next == cls) return 0;
        cls = next;
    }
    return 0;
}

static int refresh(void)
{
    uint32_t data, count, max;
    if (!rd32(ob.array, &data) || !rd32(ob.array + 4, &count) || !rd32(ob.array + 8, &max) ||
        !count || count > max || max > 0x01000000u || !void_vm_readable(data, count * 4)) return 0;
    ob.objects = data; ob.count = count;
    return 1;
}

uint32_t ob_object_count(void) { return ob.state == 1 && refresh() ? ob.count : 0; }
uint32_t ob_object_at(uint32_t index) { return index < ob.count ? at(ob.objects + index * 4) : 0; }

/* The first object in the array with this name (and, when given, this class name). */
uint32_t ob_find(const char *name, const char *class_name)
{
    if (!ob_object_count()) return 0;
    for (uint32_t i = 0; i < ob.count; ++i) {
        uint32_t object = at(ob.objects + i * 4);
        if (!object || !name_is(at(object + ob.name), name)) continue;
        if (!class_name || ob_name_of(at(object + ob.cls), class_name)) return object;
    }
    return 0;
}

uint32_t ob_property(uint32_t cls, const char *name)
{
    if (ob.state != 1) return 0;
    for (unsigned depth = 0; cls && depth < 64; ++depth) {
        uint32_t field = at(cls + ob.children);
        for (unsigned budget = 0; field && budget < 4096; ++budget) {
            if (ob_name_of(field, name)) return field;
            field = at(field + ob.next);
        }
        uint32_t next = at(cls + ob.super);
        if (next == cls) break;
        cls = next;
    }
    return 0;
}

/* A property found by its owner in the object array. The chain ob_property walks holds only the native properties of
 * some classes (the input classes among them); this one passes over every object, so call it once, not every frame. */
static uint32_t member(uint32_t owner, const char *name)
{
    if (!ob_object_count()) return 0;
    for (unsigned depth = 0; owner && depth < 64; ++depth) {
        for (uint32_t i = 0; i < ob.count; ++i) {
            uint32_t object = at(ob.objects + i * 4);
            if (object && at(object + ob.outer) == owner && name_is(at(object + ob.name), name)) return object;
        }
        uint32_t next = at(owner + ob.super);
        if (next == owner) break;
        owner = next;
    }
    return 0;
}

uint32_t ob_property_offset(uint32_t property)
{ return property && void_vm_readable(property + ob.offset, 2) ? MEM16(property + ob.offset) : 0xFFFFFFFFu; }
uint32_t ob_bool_mask(uint32_t property) { return property ? at(property + ob.mask) : 0; }

/* A bool property's value on an object: 1, 0, or -1 when unreadable. */
int ob_read_bool(uint32_t object, uint32_t property)
{
    uint32_t offset = ob_property_offset(property), mask = ob_bool_mask(property), value;
    if (!property || !mask || offset > 0x10000u || !rd32(object + offset, &value)) return -1;
    return (value & mask) != 0;
}

/* An ANSI string at an address. */
static int ansi_is(uint32_t address, const char *expected)
{
    size_t length = strlen(expected) + 1;
    if (address < 0x10000u || !void_vm_readable(address, (uint32_t)length)) return 0;
    for (size_t i = 0; i < length; ++i) if (MEM8(address + (uint32_t)i) != (uint8_t)expected[i]) return 0;
    return 1;
}

/* The name table: a TArray in .data whose entries 0 and 1 are the engine's first hard-coded names, None and
 * ByteProperty (UnNames.h), at one text offset. The index word before the text holds index << 1 (bit 0: UTF-16). */
static int discover_names(void)
{
    for (uint32_t a = DATA_START; a + 12 <= DATA_END; a += 4) {
        uint32_t data = at(a), count = at(a + 4), max = at(a + 8), first, second;
        if (count < 1000 || count > max || max > 0x01000000u || !data || !void_vm_readable(data, 8)) continue;
        first = at(data); second = at(data + 4);
        if (!first || !second) continue;
        for (uint32_t text = 4; text <= 0x20; text += 4) {
            if (!ansi_is(first + text, "None") || !ansi_is(second + text, "ByteProperty")) continue;
            ob.gnames = a; ob.text = text;
            ob.flags = text >= 8 && (at(second + text - 8) >> 1) == 1 ? text - 8 : 0;
            void_log("[objects] names %08X (%u) text+%X index+%X", a, count, text, ob.flags);
            return 1;
        }
    }
    return 0;
}

/* Discovery. The object array: a TArray in .data whose entries hold their own index at one header
 * offset. Then name/class/outer from the Core package's own objects, and the reflection layout from
 * class Object's properties, whose offsets are the header offsets just found. */
static int discover(void)
{
    uint32_t names, name_count;
    if (!ob.gnames && !discover_names()) return 0;
    if (!rd32(ob.gnames, &names) || !rd32(ob.gnames + 4, &name_count) || name_count < 1000) return 0;
    for (uint32_t a = DATA_START; a + 12 <= DATA_END; a += 4) {
        uint32_t data = at(a), count = at(a + 4), max = at(a + 8);
        if (count < 20000 || count > max || max > 0x01000000u || !data || !void_vm_readable(data, count * 4)) continue;
        for (uint32_t off = 4; off <= 0x40; off += 4) {
            int good = 1;
            for (uint32_t i = 1; i <= 64 && good; ++i) {
                uint32_t object = at(data + i * 4), value;
                good = object && rd32(object + off, &value) && value == i;
            }
            if (!good) continue;
            ob.array = a; ob.objects = data; ob.count = count; ob.index = off;
            goto found_array;
        }
    }
    return 0;
found_array:
    /* Name: the offset at which some early object is named "Object" and another "Core". */
    for (uint32_t i = 0; i < 4; ++i) {
        uint32_t object = at(ob.objects + i * 4), w[20];
        for (int k = 0; k < 20; ++k) w[k] = at(object + 4 * k);
        void_log("[objects] object %u %08X: %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X",
                 i, object, w[0], w[1], w[2], w[3], w[4], w[5], w[6], w[7], w[8], w[9], w[10], w[11], w[12], w[13],
                 w[14], w[15], w[16], w[17], w[18], w[19]);
    }
    for (uint32_t off = 0; off <= 0x40; off += 4) {
        int object = 0, core = 0;
        if (off == ob.index) continue;
        for (uint32_t i = 0; i < 4096 && i < ob.count; ++i) {
            uint32_t index;
            if (!rd32(at(ob.objects + i * 4) + off, &index) || index >= name_count) continue;
            object |= name_is(index, "Object"); core |= name_is(index, "Core");
        }
        if (object && core) { ob.name = off; break; }
    }
    if (!ob.name) return -1;
    uint32_t object_class = 0;
    for (uint32_t i = 0; i < 4096 && i < ob.count && !object_class; ++i) {
        uint32_t object = at(ob.objects + i * 4);
        if (name_is(at(object + ob.name), "Object")) object_class = object;
    }
    /* Class: an offset whose value is an object named "Class" for class Object (its class is Class). */
    for (uint32_t off = 0; off <= 0x40 && !ob.cls; off += 4) {
        uint32_t cls = at(object_class + off);
        if (off != ob.index && off != ob.name && is_object(cls) && name_is(at(cls + ob.name), "Class") &&
            at(cls + off) == cls) ob.cls = off;
    }
    /* Outer: class Object's outer is the package Core. */
    for (uint32_t off = 0; off <= 0x40 && !ob.outer; off += 4) {
        uint32_t outer = at(object_class + off);
        if (off != ob.cls && is_object(outer) && name_is(at(outer + ob.name), "Core")) ob.outer = off;
    }
    if (!ob.cls || !ob.outer) return -1;
    ob.class_class = at(object_class + ob.cls);
    /* Children and Next: a chain of fields on class Object holding both "Outer" and "Class". */
    for (uint32_t ch = 0x30; ch <= 0x90 && !ob.children; ch += 4) {
        uint32_t first = at(object_class + ch);
        if (!is_object(first)) continue;
        for (uint32_t nx = 0x20; nx <= 0x50 && !ob.children; nx += 4) {
            if (nx == ob.index || nx == ob.name || nx == ob.cls || nx == ob.outer) continue;
            uint32_t field = first;
            int outer = 0, klass = 0;
            for (unsigned n = 0; field && n < 256 && is_object(field); ++n, field = at(field + nx)) {
                uint32_t type = at(at(field + ob.cls) + ob.name);
                outer |= name_is(at(field + ob.name), "Outer") && name_is(type, "ObjectProperty");
                klass |= name_is(at(field + ob.name), "Class") && (name_is(type, "ClassProperty") || name_is(type, "ObjectProperty"));
            }
            if (outer && klass) { ob.children = ch; ob.next = nx; }
        }
    }
    if (!ob.children) return -1;
    uint32_t outer_property = 0, class_property = 0, field = at(object_class + ob.children);
    for (unsigned n = 0; field && n < 256; ++n, field = at(field + ob.next)) {
        uint32_t type = at(at(field + ob.cls) + ob.name);
        if (name_is(at(field + ob.name), "Outer") && name_is(type, "ObjectProperty")) outer_property = field;
        if (name_is(at(field + ob.name), "Class") && !name_is(type, "Function")) class_property = field;
    }
    void_log("[objects] next+%X: Outer %08X Class %08X", ob.next, outer_property, class_property);
    for (uint32_t k = 0; k < 2; ++k) {
        uint32_t object = k ? class_property : outer_property, w[32];
        for (int j = 0; j < 32; ++j) w[j] = at(object + 4 * j);
        void_log("[objects] %s: %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X "
                 "%08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X", k ? "Class" : "Outer",
                 w[0], w[1], w[2], w[3], w[4], w[5], w[6], w[7], w[8], w[9], w[10], w[11], w[12], w[13], w[14], w[15],
                 w[16], w[17], w[18], w[19], w[20], w[21], w[22], w[23], w[24], w[25], w[26], w[27], w[28], w[29], w[30], w[31]);
    }
    /* UProperty::Offset is a 16-bit field here (the Outer property: 0x18 in the high half of +3C). */
    for (uint32_t off = ob.next + 4; off <= 0x90 && !ob.offset; off += 2)
        if (MEM16(outer_property + off) == ob.outer && MEM16(class_property + off) == ob.cls) ob.offset = off;
    if (!ob.offset) return -1;
    /* Super: class Class's super chain reaches class Object. */
    /* This engine's UField keeps SuperField just before Next (class Class: +30 State, +34 Next). */
    for (uint32_t off = 0x24; off <= 0xC0 && !ob.super; off += 4) {
        if (off == ob.children || off == ob.next || off == ob.index || off == ob.name || off == ob.cls ||
            off == ob.outer) continue;
        uint32_t cls = ob.class_class;
        for (unsigned depth = 0; depth < 8; ++depth) {
            cls = at(cls + off);
            if (cls == object_class) { ob.super = off; break; }
            if (!is_object(cls)) break;
        }
    }
    if (!ob.super) {
        uint32_t w[48];
        for (int j = 0; j < 48; ++j) w[j] = at(ob.class_class + 4 * j);
        void_log("[objects] class Class %08X (Object %08X): %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X "
                 "%08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X "
                 "%08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X", ob.class_class,
                 object_class, w[0], w[1], w[2], w[3], w[4], w[5], w[6], w[7], w[8], w[9], w[10], w[11], w[12], w[13],
                 w[14], w[15], w[16], w[17], w[18], w[19], w[20], w[21], w[22], w[23], w[24], w[25], w[26], w[27], w[28],
                 w[29], w[30], w[31], w[32], w[33], w[34], w[35], w[36], w[37], w[38], w[39], w[40], w[41], w[42], w[43],
                 w[44], w[45], w[46], w[47]);
    }
    /* Bool mask: the first word after the offset that is a single bit on every BoolProperty sampled. */
    uint32_t bools[64], nbools = 0;
    for (uint32_t i = 0; i < ob.count && nbools < 64; ++i) {
        uint32_t property = at(ob.objects + i * 4);
        if (is_object(property) && name_is(at(at(property + ob.cls) + ob.name), "BoolProperty")) bools[nbools++] = property;
    }
    for (uint32_t off = (ob.offset + 4) & ~3u; nbools && off <= ob.offset + 0x80 && !ob.mask; off += 4) {
        uint32_t good = 0;
        for (uint32_t k = 0; k < nbools; ++k) { uint32_t m = at(bools[k] + off); good += m && !(m & (m - 1)); }
        if (good * 10 >= nbools * 9) ob.mask = off;
    }
    if (nbools) {
        uint32_t w[40];
        for (int j = 0; j < 40; ++j) w[j] = at(bools[0] + 4 * j);
        void_log("[objects] bool %u: %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X "
                 "%08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X %08X", nbools,
                 w[0], w[1], w[2], w[3], w[4], w[5], w[6], w[7], w[8], w[9], w[10], w[11], w[12], w[13], w[14], w[15],
                 w[16], w[17], w[18], w[19], w[20], w[21], w[22], w[23], w[24], w[25], w[26], w[27], w[28], w[29], w[30], w[31],
                 w[32], w[33], w[34], w[35], w[36], w[37], w[38], w[39]);
    }
    void_log("[objects] objects %08X (%u) index+%X name+%X class+%X outer+%X next+%X super+%X children+%X offset+%X mask+%X",
             ob.array, ob.count, ob.index, ob.name, ob.cls, ob.outer, ob.next, ob.super, ob.children, ob.offset, ob.mask);
    return ob.super && ob.mask ? 1 : -1;
}

int ob_ready(void)
{
    if (ob.state) return ob.state == 1 && refresh();
    /* Before the engine has made its objects the scan finds nothing; retry for a while. */
    if (ob.attempts++ % 32) return 0;
    int result = discover();
    if (result == 1) ob.state = 1;
    else if (result < 0 || ob.attempts > 32u * 600u) {
        ob.state = -1;
        void_log("[objects] object layout not found (index+%X name+%X class+%X outer+%X children+%X offset+%X)",
                 ob.index, ob.name, ob.cls, ob.outer, ob.children, ob.offset);
    }
    return ob.state == 1;
}

/* ------------------------------------------------------------------ probe */
static char probe_lines[16][256];
static int probe_count;
static uint8_t probe_once[16];
static time_t probe_mtime;
static uint64_t probe_checked, probe_watched;
static char watch_last[16][64][96];
static uint32_t watch_object[16][64];

static void probe_reload(void)
{
    char path[1100];
    struct stat st;
    snprintf(path, sizeof path, "%s/objprobe.txt", void_data_dir());
    if (stat(path, &st) || st.st_mtime == probe_mtime) return;
    probe_mtime = st.st_mtime;
    FILE *file = fopen(path, "r");
    if (!file) return;
    probe_count = 0;
    while (probe_count < 16 && fgets(probe_lines[probe_count], sizeof probe_lines[0], file)) {
        char *line = probe_lines[probe_count];
        line[strcspn(line, "\r\n#")] = 0;
        if (*line) probe_once[probe_count++] = 0;
    }
    fclose(file);
    memset(watch_last, 0, sizeof watch_last);
    memset(watch_object, 0, sizeof watch_object);
    void_log("[objects] probe: %d commands", probe_count);
}

static const char *type_of(uint32_t property, char *out, size_t size)
{
    if (!ob_object_name(ob_class(property), out, size)) snprintf(out, size, "?");
    return out;
}

static void value_text(uint32_t object, uint32_t property, char *out, size_t size)
{
    char type[64], name[96];
    uint32_t offset = ob_property_offset(property), value;
    type_of(property, type, sizeof type);
    if (offset > 0x10000u || !rd32(object + offset, &value)) { snprintf(out, size, "?"); return; }
    if (!strcmp(type, "BoolProperty")) snprintf(out, size, "%d", ob_read_bool(object, property));
    else if (!strcmp(type, "ByteProperty")) snprintf(out, size, "%u", value & 0xFF);
    else if (!strcmp(type, "FloatProperty")) { float f; memcpy(&f, &value, 4); snprintf(out, size, "%g", f); }
    else if (!strcmp(type, "NameProperty")) { ob_name_text(value, name, sizeof name); snprintf(out, size, "'%s'", name); }
    else if (!strcmp(type, "ObjectProperty") || !strcmp(type, "ClassProperty") || !strcmp(type, "ComponentProperty")) {
        if (!value) snprintf(out, size, "None");
        else if (ob_object_name(value, name, sizeof name)) snprintf(out, size, "%s", name);
        else snprintf(out, size, "%08X", value);
    } else if (!strcmp(type, "ArrayProperty")) snprintf(out, size, "[%u]", at(object + offset + 4));
    else snprintf(out, size, "%08X", value);
}

static int live(uint32_t object)
{
    char name[96];
    return ob_object_name(object, name, sizeof name) && strncmp(name, "Default__", 9);
}

static void probe_run(int line, int periodic)
{
    char copy[256], *words[12];
    int n = 0;
    snprintf(copy, sizeof copy, "%s", probe_lines[line]);
    for (char *word = strtok(copy, " \t"); word && n < 12; word = strtok(NULL, " \t")) words[n++] = word;
    if (n < 2) return;
    int watch = !strcmp(words[0], "watch");
    if (watch != periodic || (!watch && probe_once[line])) return;
    probe_once[line] = 1;
    uint32_t cls = ob_find(words[1], "Class");
    if (!cls) { if (!watch) void_log("[objects] %s: no class %s", words[0], words[1]); return; }
    char name[96], type[64], text[96], outer[96];
    if (!strcmp(words[0], "props")) {
        for (uint32_t c = cls; c; c = at(c + ob.super)) {
            ob_object_name(c, name, sizeof name);
            void_log("[objects] class %s", name);
            for (uint32_t f = at(c + ob.children); f; f = at(f + ob.next)) {
                ob_object_name(f, name, sizeof name); type_of(f, type, sizeof type);
                if (strcmp(type, "Function") && strcmp(type, "State") && strcmp(type, "Const") && strcmp(type, "Enum") &&
                    strcmp(type, "ScriptStruct"))
                    void_log("[objects]   +%04X %s %s mask %X", ob_property_offset(f), type, name,
                             !strcmp(type, "BoolProperty") ? ob_bool_mask(f) : 0);
            }
            if (at(c + ob.super) == c) break;
        }
        return;
    }
    uint32_t properties[10] = {0};
    for (int i = 2; i < n; ++i) {
        properties[i - 2] = ob_property(cls, words[i]);
        if (!properties[i - 2]) properties[i - 2] = member(cls, words[i]);
    }
    int slot = 0;
    for (uint32_t i = 0; i < ob.count && slot < 64; ++i) {
        uint32_t object = at(ob.objects + i * 4);
        if (!live(object) || !ob_is_a(ob_class(object), words[1])) continue;
        ob_object_name(object, name, sizeof name);
        ob_object_name(ob_class(object), type, sizeof type);
        if (!ob_object_name(ob_outer(object), outer, sizeof outer)) snprintf(outer, sizeof outer, "-");
        if (!watch) { void_log("[objects] %s %s %08X class %s outer %s", words[1], name, object, type, outer); ++slot; continue; }
        char line_text[600];
        int length = snprintf(line_text, sizeof line_text, "%s", "");
        for (int p = 0; p < n - 2 && length < (int)sizeof line_text - 100; ++p) {
            if (!properties[p]) snprintf(text, sizeof text, "(none)");
            else value_text(object, properties[p], text, sizeof text);
            length += snprintf(line_text + length, sizeof line_text - length, " %s=%s", words[p + 2], text);
        }
        uint32_t hash = 2166136261u;
        for (const char *c = line_text; *c; ++c) hash = (hash ^ (uint8_t)*c) * 16777619u;
        char key[96];
        snprintf(key, sizeof key, "%08X", hash);
        if (watch_object[line][slot] != object || strcmp(watch_last[line][slot], key)) {
            watch_object[line][slot] = object;
            snprintf(watch_last[line][slot], sizeof watch_last[0][0], "%s", key);
            void_log("[objects] %s %s (%s):%s", words[1], name, type, line_text);
        }
        ++slot;
    }
}

void ob_probe_tick(void)
{
    uint64_t now = void_monotonic_ns();
    if (now - probe_checked > UINT64_C(1000000000)) { probe_checked = now; probe_reload(); }
    if (!probe_count || !ob_ready()) return;
    for (int i = 0; i < probe_count; ++i) probe_run(i, 0);
    if (now - probe_watched > UINT64_C(250000000)) {
        probe_watched = now;
        for (int i = 0; i < probe_count; ++i) probe_run(i, 1);
    }
}

/* ------------------------------------------------------------- gameplay state
 * Whether the player is in control of Batman, for the touch pad (GameActivity.nativeTouchPadState). The player
 * controller holds a pointer to each Scaleform screen while it is open and clears it when the screen closes
 * (seen on the device, 2026-12-18): the front end (FrontendMovie, with GenericErrorMovie for its error boxes), the
 * pause menu (PauseMenuMovie), and the screens of the back menu (map, upgrades, Riddler challenges, character bios,
 * the detective mode's investigation). Those pause the world (WorldInfo.Pauser) but are driven by the pad's buttons
 * and sticks (the triggers zoom the map), so the touch pad stays there, with its camera side as a stick. */
static struct {
    int resolved;
    uint32_t pc_class, world_class, player_pawn_class;
    uint32_t pawn, cinematic, cinematic_mask, bink, bink_mask, hud_prompt, from_kismet, pauser;
    uint32_t frontend, error, pause_menu, back[5];
    uint32_t pc, worlds[16];
    int world_count;
    uint64_t polled, scanned;
} gp;
static int gameplay_state = OB_STATE_UNKNOWN;

static int class_chain_has(uint32_t cls, uint32_t wanted)
{
    for (unsigned depth = 0; cls && depth < 64; ++depth) {
        if (cls == wanted) return 1;
        uint32_t next = at(cls + ob.super);
        if (next == cls) return 0;
        cls = next;
    }
    return 0;
}

static int instance_of(uint32_t object, uint32_t cls)
{
    char name[16];
    return cls && is_object(object) && class_chain_has(at(object + ob.cls), cls) &&
        ob_name_text(at(object + ob.name), name, sizeof name) && strncmp(name, "Default__", 9);
}

static uint32_t offset_of(uint32_t cls, const char *name)
{
    uint32_t property = ob_property(cls, name);
    return property ? ob_property_offset(property) : 0;
}

static int gp_resolve(void)
{
    uint32_t pc = ob_find("RPlayerController", "Class"), world = ob_find("WorldInfo", "Class");
    uint32_t prompt = ob_find("RHUDPrompt", "Class");
    if (!pc || !world || !prompt) return 0;   /* not loaded yet */
    static const char *const back[] = { "MapMovie", "UpgradesMovie", "RiddlerMovie", "BioMovie", "InvestigateMovie" };
    uint32_t p_cine = ob_property(pc, "bCinematicMode"), p_bink = ob_property(pc, "bInBink");
    gp.pawn = offset_of(pc, "Pawn"); gp.hud_prompt = offset_of(pc, "HUDPrompt");
    gp.from_kismet = offset_of(prompt, "FromKismet"); gp.pauser = offset_of(world, "Pauser");
    gp.frontend = offset_of(pc, "FrontendMovie"); gp.error = offset_of(pc, "GenericErrorMovie");
    gp.pause_menu = offset_of(pc, "PauseMenuMovie");
    int missing = !p_cine || !gp.pawn || !gp.hud_prompt || !gp.from_kismet || !gp.pauser || !gp.frontend ||
        !gp.error || !gp.pause_menu;
    for (int i = 0; i < 5; ++i) missing |= !(gp.back[i] = offset_of(pc, back[i]));
    if (missing) {
        void_log("[objects] gameplay: missing properties (bCinematicMode %X Pawn+%X HUDPrompt+%X FromKismet+%X "
                 "Pauser+%X FrontendMovie+%X GenericErrorMovie+%X PauseMenuMovie+%X)", p_cine, gp.pawn, gp.hud_prompt,
                 gp.from_kismet, gp.pauser, gp.frontend, gp.error, gp.pause_menu);
        return -1;
    }
    gp.pc_class = pc; gp.world_class = world;
    gp.player_pawn_class = ob_find("RPawnPlayer", "Class");   /* Batman (RPawnPlayerBm) or another playable pawn */
    gp.cinematic = ob_property_offset(p_cine); gp.cinematic_mask = ob_bool_mask(p_cine);
    gp.bink = p_bink ? ob_property_offset(p_bink) : 0; gp.bink_mask = p_bink ? ob_bool_mask(p_bink) : 0;
    void_log("[objects] gameplay: Pawn+%X bCinematicMode+%X/%X bInBink+%X/%X HUDPrompt+%X Pauser+%X "
             "FrontendMovie+%X PauseMenuMovie+%X MapMovie+%X", gp.pawn, gp.cinematic, gp.cinematic_mask, gp.bink,
             gp.bink_mask, gp.hud_prompt, gp.pauser, gp.frontend, gp.pause_menu, gp.back[0]);
    return 1;
}

/* The player controller and the world infos, found by one pass over the objects. */
static void gp_scan(void)
{
    gp.pc = 0; gp.world_count = 0;
    uint32_t count = ob_object_count();
    for (uint32_t i = 0; i < count; ++i) {
        uint32_t object = at(ob.objects + i * 4), cls;
        if (!object || !rd32(object + ob.cls, &cls) || !cls) continue;
        if (!gp.pc && class_chain_has(cls, gp.pc_class) && instance_of(object, cls)) gp.pc = object;
        else if (gp.world_count < 16 && class_chain_has(cls, gp.world_class) && instance_of(object, cls))
            gp.worlds[gp.world_count++] = object;
    }
}

static int flag(uint32_t object, uint32_t offset, uint32_t mask)
{
    uint32_t value;
    return rd32(object + offset, &value) && (value & mask);
}

/* A screen pointer of the controller that names a live object. */
static int open_movie(uint32_t offset) { return is_object(at(gp.pc + offset)); }

int ob_gameplay_state(void) { return __atomic_load_n(&gameplay_state, __ATOMIC_ACQUIRE); }

void ob_gameplay_tick(void)
{
    uint64_t now = void_monotonic_ns();
    if (now - gp.polled < UINT64_C(100000000)) return;
    gp.polled = now;
    int state = OB_STATE_UNKNOWN;
    if (gp.resolved >= 0 && ob_ready()) {
        if (!gp.resolved) gp.resolved = gp_resolve();
        if (gp.resolved == 1) {
            /* Objects come and go with map loads: rescan every 2 s, or at once when the controller is gone. */
            if (now - gp.scanned > UINT64_C(2000000000) || !instance_of(gp.pc, gp.pc_class)) {
                gp.scanned = now; gp_scan();
            }
            state = 0;
            if (!instance_of(gp.pc, gp.pc_class)) state |= OB_STATE_NO_PLAYER;
            else {
                uint32_t pawn = at(gp.pc + gp.pawn);
                if (!pawn) state |= OB_STATE_NO_PLAYER;
                /* The front end's map gives the controller a plain RPawn, and its title screen ("Press Start")
                 * shows before FrontendMovie: a menu, where a tap is a click. */
                else if (gp.player_pawn_class && !instance_of(pawn, gp.player_pawn_class)) state |= OB_STATE_MENU;
                if (gp.bink_mask && flag(gp.pc, gp.bink, gp.bink_mask)) state |= OB_STATE_MOVIE;
                if (flag(gp.pc, gp.cinematic, gp.cinematic_mask)) {
                    uint32_t prompt = at(gp.pc + gp.hud_prompt);
                    state |= is_object(prompt) && at(prompt + gp.from_kismet) ? OB_STATE_PROMPT : OB_STATE_CINEMATIC;
                }
                if (open_movie(gp.frontend) || open_movie(gp.error)) state |= OB_STATE_MENU;
                if (open_movie(gp.pause_menu)) state |= OB_STATE_PAUSED;
                for (int i = 0; i < 5; ++i)
                    if (open_movie(gp.back[i])) state |= OB_STATE_MINIGAME;
            }
            /* Another pause than a screen of the back menu also hides the pad. */
            for (int i = 0; i < gp.world_count && !(state & (OB_STATE_MINIGAME | OB_STATE_PAUSED)); ++i)
                if (instance_of(gp.worlds[i], gp.world_class) && at(gp.worlds[i] + gp.pauser)) {
                    state |= OB_STATE_PAUSED;
                    break;
                }
        }
    }
    if (state >= 0 && !(state & ~(OB_STATE_PROMPT | OB_STATE_MINIGAME))) state |= OB_STATE_GAMEPLAY;
    int before = __atomic_exchange_n(&gameplay_state, state, __ATOMIC_ACQ_REL);
    if (before != state) {
        static const char *const names[] = {"gameplay", "prompt", "no-player", "movie", "cinematic", "menu", "paused",
                                              "minigame"};
        char text[128] = "unknown";
        if (state >= 0) {
            int length = 0;
            text[0] = 0;
            for (int bit = 0; bit < 8; ++bit)
                if (state & (1 << bit)) length += snprintf(text + length, sizeof text - length, " %s", names[bit]);
        }
        void_log("[objects] state%s%s", state >= 0 ? "" : " ", text);
    }
}

/* --------------------------------------------------------------- camera speed
 * UInput::Exec reads "Speed=" out of a binding's command text at every stick event, so a changed text works at once.
 * The bindings are the ones AsylumConfig.cameraSpeed writes into BmInput.ini for the next start, with the same
 * values. Every PlayerInput is changed, the class defaults included: a map load makes new ones from those. */
static int camera_percent;

void ob_camera_speed(int percent) { __atomic_store_n(&camera_percent, percent, __ATOMIC_RELEASE); }

/* The ANSI text in a guest UTF-16 string from `at_char` on. */
static int wide_is(uint32_t text, uint32_t length, uint32_t at_char, const char *expected)
{
    size_t n = strlen(expected);
    if (at_char + n > length) return 0;
    for (size_t i = 0; i < n; ++i) if (MEM16(text + (at_char + (uint32_t)i) * 2) != (uint8_t)expected[i]) return 0;
    return 1;
}

static int wide_has(uint32_t text, uint32_t length, const char *expected)
{
    for (uint32_t i = 0; i < length; ++i) if (wide_is(text, length, i, expected)) return 1;
    return 0;
}

/* One binding's command: its first axis speed, in place, in the digits it has ("1.00" or "1.0"). */
static int camera_command(uint32_t text, uint32_t length, int percent)
{
    static const char turn[] = "Axis aTurn Speed=", look[] = "Axis aLookup Speed=";
    if (!text || !length || length > 512 || !void_vm_writable(text, length * 2)) return 0;
    int turns = wide_is(text, length, 0, turn);
    if (!turns && !wide_is(text, length, 0, look)) return 0;
    uint32_t start = turns ? sizeof turn - 1 : sizeof look - 1, end = start;
    while (end < length && (MEM16(text + end * 2) == '.' || (MEM16(text + end * 2) >= '0' && MEM16(text + end * 2) <= '9'))) ++end;
    if (end - start < 3 || end - start > 8 || MEM16(text + (start + 1) * 2) != '.') return 0;
    float speed = (turns || wide_has(text, length, "aRawRHJoyUp") ? 1.0f : 0.8f) * (float)percent / 100.0f;
    char digits[16];
    if (snprintf(digits, sizeof digits, "%.*f", (int)(end - start) - 2, speed) != (int)(end - start)) return 0;
    for (uint32_t i = 0; i < end - start; ++i) MEM16(text + (start + i) * 2) = (uint8_t)digits[i];
    return 1;
}

void ob_camera_tick(void)
{
    /* A map load brings a new controller with a new input: the chosen speed goes in again then, whatever the engine
     * made it from. */
    static int chosen;
    static uint32_t controller;
    if (chosen && gp.pc && gp.pc != controller && !__atomic_load_n(&camera_percent, __ATOMIC_ACQUIRE))
        ob_camera_speed(chosen);
    if (!__atomic_load_n(&camera_percent, __ATOMIC_ACQUIRE) || !ob_ready()) return;
    controller = gp.pc;
    int percent = __atomic_exchange_n(&camera_percent, 0, __ATOMIC_ACQ_REL), inputs = 0, changed = 0;
    chosen = percent;
    uint32_t input = ob_find("PlayerInput", "Class"), bind = ob_find("KeyBind", "ScriptStruct");
    uint32_t array = member(input, "Bindings"), text = member(bind, "Command"), last = 0;
    uint32_t bindings = array ? ob_property_offset(array) : 0, command = text ? ob_property_offset(text) : 0;
    /* The structure's size: its flags share its last word. */
    for (uint32_t i = 0; bind && i < ob.count; ++i) {
        uint32_t object = at(ob.objects + i * 4);
        if (!object || at(object + ob.outer) != bind) continue;
        uint32_t offset = ob_property_offset(object);
        if (offset < 256 && offset > last) last = offset;
    }
    uint32_t stride = last + 4;
    if (percent < 1 || percent > 100 || !input || !bindings || !command || last < command + 12 || stride > 64) {
        void_log("[objects] camera speed %d%%: no key bindings (PlayerInput %08X Bindings+%X KeyBind %08X Command+%X flags+%X)",
                 percent, input, bindings, bind, command, last);
        return;
    }
    for (uint32_t i = 0; i < ob.count; ++i) {
        uint32_t object = at(ob.objects + i * 4), data, count;
        if (!is_object(object) || !class_chain_has(at(object + ob.cls), input)) continue;
        if (!rd32(object + bindings, &data) || !rd32(object + bindings + 4, &count) || !count || count > 4096 ||
            !void_vm_readable(data, count * stride)) continue;
        ++inputs;
        for (uint32_t k = 0; k < count; ++k) {
            uint32_t entry = data + k * stride;
            if (!name_is(at(entry), "XboxTypeS_RightX") && !name_is(at(entry), "XboxTypeS_RightY")) continue;
            changed += camera_command(at(entry + command), at(entry + command + 4), percent);
        }
    }
    void_log("[objects] camera speed %d%%: %d bindings of %d inputs", percent, changed, inputs);
}
