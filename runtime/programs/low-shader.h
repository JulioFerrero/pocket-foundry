#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define HALF_PREFIX "pocketfoundry_half_"
#define SAMPLER_2D "sampler2D"
#define TEXTURE_SIZE "textureSize"
#define TEXEL_FETCH "texelFetch"
#define LENGTH(word) (sizeof word - 1)

struct names {
    int count;
    char** name;
    size_t* end;
    int failed;
};

static int names_has(const struct names* n, const char* name, size_t length) {
    for (int i = 0; i < n->count; i++)
        if (strlen(n->name[i]) == length && !memcmp(n->name[i], name, length)) return 1;
    return 0;
}

static void names_add_at(struct names* n, const char* name, size_t length, size_t end) {
    if (names_has(n, name, length)) return;
    char** names = realloc(n->name, sizeof(char*) * (n->count + 1));
    if (names) n->name = names;
    size_t* ends = names ? realloc(n->end, sizeof(size_t) * (n->count + 1)) : NULL;
    if (ends) n->end = ends;
    char* copy = ends ? strndup(name, length) : NULL;
    if (!copy) {
        n->failed = 1;
        return;
    }
    n->end[n->count] = end;
    n->name[n->count++] = copy;
}

static void names_add(struct names* n, const char* name, size_t length) { names_add_at(n, name, length, 0); }

static size_t names_end(const struct names* n, const char* name) {
    for (int i = 0; i < n->count; i++)
        if (!strcmp(n->name[i], name)) return n->end[i];
    return 0;
}

static void names_free(struct names* n) {
    for (int i = 0; i < n->count; i++) free(n->name[i]);
    free(n->name);
    free(n->end);
    n->count = 0;
    n->name = NULL;
    n->end = NULL;
    n->failed = 0;
}

struct text {
    char* s;
    size_t length, room;
    int failed;
};

static void text_add(struct text* t, const char* s, size_t length) {
    if (t->failed) return;
    if (t->length + length + 1 > t->room) {
        const size_t room = (t->length + length + 1) * 2;
        char* grown = realloc(t->s, room);
        if (!grown) {
            t->failed = 1;
            return;
        }
        t->s = grown;
        t->room = room;
    }
    memcpy(t->s + t->length, s, length);
    t->length += length;
    t->s[t->length] = 0;
}

static void text_puts(struct text* t, const char* s) { text_add(t, s, strlen(s)); }

static int word(char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'; }
static int space(char c) { return c == ' ' || c == '\t' || c == '\n' || c == '\r'; }

static int is_word(const char* w, size_t length, const char* name) {
    return length == strlen(name) && !memcmp(w, name, length);
}

static const char* word_before(const char* src, const char* at, size_t* length) {
    const char* p = at;
    while (p > src && space(p[-1])) p--;
    const char* end = p;
    while (p > src && word(p[-1])) p--;
    *length = end - p;
    return p;
}

static const char* past_comment(const char* at) {
    if (at[0] == '/' && at[1] == '/') return at + strcspn(at, "\n");
    if (at[0] != '/' || at[1] != '*') return at;
    const char* end = strstr(at + 2, "*/");
    return end ? end + 2 : at + strlen(at);
}

static void add_sampler(const char* src, const char* at, struct names* out) {
    if ((at > src && word(at[-1])) || word(at[LENGTH(SAMPLER_2D)])) return;
    size_t n;
    const char* w = word_before(src, at, &n);
    if (is_word(w, n, "lowp") || is_word(w, n, "highp") || is_word(w, n, "mediump")) w = word_before(src, w, &n);
    if (!is_word(w, n, "uniform")) return;
    const char* name = at + LENGTH(SAMPLER_2D);
    while (space(*name)) name++;
    const char* stop = name;
    while (word(*stop)) stop++;
    const char* semicolon = stop;
    while (space(*semicolon)) semicolon++;
    if (stop > name && *semicolon == ';') names_add_at(out, name, stop - name, semicolon + 1 - src);
}

static void find_samplers(const char* src, struct names* out) {
    for (const char* at = src; *at;) {
        const char* code = past_comment(at);
        if (code != at) at = code;
        else if (!strncmp(at, SAMPLER_2D, LENGTH(SAMPLER_2D))) add_sampler(src, at, out), at += LENGTH(SAMPLER_2D);
        else at++;
    }
}

static void rewrite(const char* src, size_t from, size_t to, const struct names* samplers, struct names* used,
                    struct text* out) {
    size_t i = from;
    while (i < to) {
        const char* a = strstr(src + i, TEXTURE_SIZE);
        const char* b = strstr(src + i, TEXEL_FETCH);
        if (a && (size_t)(a - src) >= to) a = NULL;
        if (b && (size_t)(b - src) >= to) b = NULL;
        if (!a && !b) {
            text_add(out, src + i, to - i);
            return;
        }
        const char* at = !b || (a && a < b) ? a : b;
        const int size = at == a;
        const size_t name_end = (at - src) + (size ? LENGTH(TEXTURE_SIZE) : LENGTH(TEXEL_FETCH));
        size_t open = name_end;
        while (open < to && space(src[open])) open++;
        if ((at > src && word(at[-1])) || open >= to || src[open] != '(' || word(src[name_end])) {
            text_add(out, src + i, name_end - i);
            i = name_end;
            continue;
        }
        size_t starts[8], ends[8];
        int count = 0, depth = 0;
        size_t start = open + 1, close = 0;
        for (size_t k = open + 1; k < to; k++) {
            const char c = src[k];
            if (c == '(') depth++;
            else if (c == ')' && depth > 0) depth--;
            else if ((c == ',' || c == ')') && depth == 0) {
                if (count < 8) starts[count] = start, ends[count] = k;
                count++;
                start = k + 1;
                if (c == ')') {
                    close = k;
                    break;
                }
            }
        }
        size_t n0 = count ? starts[0] : 0, n1 = count ? ends[0] : 0;
        while (n0 < n1 && space(src[n0])) n0++;
        while (n1 > n0 && space(src[n1 - 1])) n1--;
        if (!close || count > 8 || !names_has(samplers, src + n0, n1 - n0) || (!size && count < 2)) {
            text_add(out, src + i, name_end - i);
            i = name_end;
            continue;
        }
        names_add(used, src + n0, n1 - n0);
        char shift[160];
        snprintf(shift, sizeof shift, HALF_PREFIX "%.*s", (int)(n1 - n0), src + n0);
        text_add(out, src + i, (at - src) - i);
        if (size) text_puts(out, "(");
        text_puts(out, size ? TEXTURE_SIZE "(" : TEXEL_FETCH "(");
        text_add(out, src + n0, n1 - n0);
        for (int k = 1; k < count; k++) {
            text_puts(out, ", ");
            if (!size && k == 1) text_puts(out, "((");
            rewrite(src, starts[k], ends[k], samplers, used, out);
            if (!size && k == 1) {
                text_puts(out, ") >> ");
                text_puts(out, shift);
                text_puts(out, ")");
            }
        }
        text_puts(out, ")");
        if (size) {
            text_puts(out, " << ");
            text_puts(out, shift);
            text_puts(out, ")");
        }
        i = close + 1;
    }
}

static char* rewrite_shader(const char* src, struct names* used) {
    if (!strstr(src, TEXTURE_SIZE) && !strstr(src, TEXEL_FETCH)) return NULL;
    struct names samplers = {0};
    find_samplers(src, &samplers);
    struct text out = {0};
    if (samplers.count) rewrite(src, 0, strlen(src), &samplers, used, &out);
    if (!used->count || samplers.failed || used->failed || out.failed) {
        names_free(&samplers);
        names_free(used);
        free(out.s);
        return NULL;
    }
    struct text declared = {0};
    const size_t length = strlen(src);
    size_t from = 0;
    for (;;) {
        size_t next = (size_t)-1;
        const char* name = NULL;
        for (int i = 0; i < used->count; i++) {
            const size_t end = names_end(&samplers, used->name[i]);
            if (end > from && end < next) next = end, name = used->name[i];
        }
        if (!name) break;
        text_add(&declared, src + from, next - from);
        text_puts(&declared, "\nuniform int " HALF_PREFIX);
        text_puts(&declared, name);
        text_puts(&declared, ";");
        from = next;
    }
    text_add(&declared, src + from, length - from);
    names_free(&samplers);
    struct names again = {0};
    out.length = 0;
    if (!declared.failed) {
        find_samplers(declared.s, &samplers);
        if (!samplers.failed) rewrite(declared.s, 0, declared.length, &samplers, &again, &out);
    }
    const int written = !declared.failed && !samplers.failed && !again.failed && !out.failed;
    names_free(&samplers);
    names_free(&again);
    free(declared.s);
    if (written) return out.s;
    names_free(used);
    free(out.s);
    return NULL;
}
