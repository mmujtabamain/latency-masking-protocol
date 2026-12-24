// Configure the vendored platform backend without requiring autotools, and put a seeded
// impairment stage beneath ENet's datagram send so that delay, jitter and loss act on the
// wire: ENet's retransmissions, RTT estimates and ordering then respond as on a real path.
#define enet_socket_receive lmp_real_socket_receive
#define enet_socket_destroy lmp_real_socket_destroy
#ifdef _WIN32
#define enet_socket_send lmp_real_socket_send
#include "../../vendor/enet/win32.c"
#undef enet_socket_send
#else
#define HAS_FCNTL 1
#define HAS_INET_PTON 1
#define HAS_INET_NTOP 1
#define HAS_MSGHDR_FLAGS 1
#define HAS_SOCKLEN_T 1
#define HAS_GETADDRINFO 1
#define HAS_GETNAMEINFO 1
#define HAS_POLL 1
#define enet_socket_send lmp_real_socket_send
#include "../../vendor/enet/unix.c"
#undef enet_socket_send
#endif

#undef enet_socket_receive
#undef enet_socket_destroy
#include <stdint.h>
#include <stdlib.h>
#include <time.h>
#include <string.h>

#define LMP_IMPAIR_RULES 64
#define LMP_IMPAIR_QUEUE 8192
#define LMP_DATAGRAM 1500

// A rule applies to datagrams sent from `socket` to destination `port` (0: any port).
typedef struct {
    int used;
    ENetSocket socket;
    int port;
    enet_uint32 delay_us;
    enet_uint32 jitter_us;
    enet_uint32 loss_ppm;
} LmpImpairRule;

typedef struct {
    uint64_t due_us;
    ENetSocket socket;
    ENetAddress address;
    size_t length;
    unsigned char bytes[LMP_DATAGRAM];
} LmpDelayed;

static LmpImpairRule lmp_rules[LMP_IMPAIR_RULES];
static LmpDelayed *lmp_queue;
static int lmp_queued;
static uint64_t lmp_state = 0x9E3779B97F4A7C15ull;
static int lmp_active;
static uint64_t lmp_dropped, lmp_delayed_count, lmp_overflow;
static int lmp_capacity = LMP_IMPAIR_QUEUE;

static uint64_t lmp_now_us(void) {
#ifdef _WIN32
    LARGE_INTEGER frequency, counter;
    QueryPerformanceFrequency(&frequency);
    QueryPerformanceCounter(&counter);
    return (uint64_t)(counter.QuadPart / frequency.QuadPart) * 1000000ull +
           (uint64_t)(counter.QuadPart % frequency.QuadPart) * 1000000ull / (uint64_t)frequency.QuadPart;
#else
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000ull + (uint64_t)ts.tv_nsec / 1000ull;
#endif
}

static uint64_t lmp_random(void) {
    uint64_t z = (lmp_state += 0x9E3779B97F4A7C15ull);
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ull;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBull;
    return z ^ (z >> 31);
}

void lmp_impair_seed(uint64_t seed) { lmp_state = seed ? seed : 1; }

// Sets or clears (all zero) the rule for socket -> port. Returns 0, or -1 when the table is full.
int lmp_impair_socket(ENetSocket socket, int port, enet_uint32 delay_us, enet_uint32 jitter_us, enet_uint32 loss_ppm) {
    LmpImpairRule *free_rule = NULL;
    for (int i = 0; i < LMP_IMPAIR_RULES; i++) {
        LmpImpairRule *r = &lmp_rules[i];
        if (r->used && r->socket == socket && r->port == port) { free_rule = r; break; }
        if (!r->used && !free_rule) free_rule = r;
    }
    if (!free_rule) return -1;
    if (!delay_us && !jitter_us && !loss_ppm) {
        memset(free_rule, 0, sizeof *free_rule);
    } else {
        *free_rule = (LmpImpairRule){ 1, socket, port, delay_us, jitter_us, loss_ppm };
        lmp_active = 1;
        if (!lmp_queue) lmp_queue = calloc(LMP_IMPAIR_QUEUE, sizeof *lmp_queue);
    }
    return 0;
}

// Limits how many datagrams the stage may hold (1..LMP_IMPAIR_QUEUE); returns the previous limit.
// Tests use it to reach the overflow path without sending thousands of datagrams.
int lmp_impair_capacity(int capacity) {
    int previous = lmp_capacity;
    lmp_capacity = capacity < 1 ? 1 : capacity > LMP_IMPAIR_QUEUE ? LMP_IMPAIR_QUEUE : capacity;
    return previous;
}

// Datagrams the stage dropped as configured loss, delayed, and discarded on its own (overflow:
// the queue was full or the datagram too large). Overflow is reported to ENet as sent, so it
// looks like loss to the sender: callers must surface it (shared::Impairments.report).
void lmp_impair_stats(uint64_t *dropped, uint64_t *delayed, uint64_t *overflow) {
    *dropped = lmp_dropped;
    *delayed = lmp_delayed_count;
    *overflow = lmp_overflow;
}

static LmpImpairRule *lmp_rule(ENetSocket socket, int port) {
    LmpImpairRule *fallback = NULL;
    for (int i = 0; i < LMP_IMPAIR_RULES; i++) {
        LmpImpairRule *r = &lmp_rules[i];
        if (!r->used || r->socket != socket) continue;
        if (r->port == port) return r;
        if (r->port == 0) fallback = r;
    }
    return fallback;
}

// Receive after the OS read but before ENet processes ACKs, handshakes or game traffic.
// Each delayed socket has one bounded FIFO. A live reduction cannot overtake queued packets.
typedef struct LmpIncoming {
    struct LmpIncoming *next;
    LmpDelayed packet;
} LmpIncoming;

typedef struct {
    ENetSocket socket;
    enet_uint32 delay;
    int count;
    LmpIncoming *first, *last;
} LmpInbox;

static LmpInbox inboxes[LMP_IMPAIR_RULES];
static int inbox_count;

static LmpInbox *inbox_for(ENetSocket socket) {
    for (int i = 0; i < inbox_count; i++)
        if (inboxes[i].socket == socket) return &inboxes[i];
    return NULL;
}

int lmp_receive_delay(ENetHost *host, enet_uint32 delay) {
    if (!host) return -1;
    LmpInbox *box = inbox_for(host->socket);
    if (!box) {
        if (!delay) return 0;
        if (inbox_count == LMP_IMPAIR_RULES) return -1;
        box = &inboxes[inbox_count++];
        *box = (LmpInbox){ .socket = host->socket };
    }
    box->delay = delay;
    return 0;
}

int enet_socket_receive(ENetSocket socket, ENetAddress *address, ENetBuffer *buffers, size_t count) {
    LmpInbox *box = inbox_for(socket);
    if (!box || (!box->delay && !box->first))
        return lmp_real_socket_receive(socket, address, buffers, count);
    // ENet's protocol service supplies one contiguous receive buffer.
    if (count != 1 || !address) return -1;
    if (box->first && box->first->packet.due_us <= lmp_now_us()) {
        LmpIncoming *item = box->first;
        box->first = item->next;
        if (!box->first) box->last = NULL;
        box->count--;
        int n = (int)item->packet.length;
        if ((size_t)n > buffers->dataLength) n = -2;
        else {
            *address = item->packet.address;
            memcpy(buffers->data, item->packet.bytes, n);
        }
        free(item);
        return n;
    }
    int n = lmp_real_socket_receive(socket, address, buffers, count);
    if (n <= 0) return n;
    LmpIncoming *item = box->count < LMP_IMPAIR_QUEUE && n <= LMP_DATAGRAM ? malloc(sizeof *item) : NULL;
    if (!item) { lmp_overflow++; return -2; }
    item->next = NULL;
    item->packet.due_us = lmp_now_us() + box->delay;
    item->packet.address = *address;
    item->packet.length = n;
    memcpy(item->packet.bytes, buffers->data, n);
    if (box->last) box->last->next = item;
    else box->first = item;
    box->last = item;
    box->count++;
    lmp_delayed_count++;
    return -2; // ENet continues draining the socket this iteration.
}

void enet_socket_destroy(ENetSocket socket) {
    // File descriptors can be reused immediately on reconnect.
    LmpInbox *box = inbox_for(socket);
    if (box) {
        while (box->first) {
            LmpIncoming *item = box->first;
            box->first = item->next;
            free(item);
        }
        *box = inboxes[--inbox_count];
    }
    for (int i = 0; i < LMP_IMPAIR_RULES; i++)
        if (lmp_rules[i].socket == socket) lmp_rules[i].used = 0;
    int kept = 0;
    for (int i = 0; i < lmp_queued; i++)
        if (lmp_queue[i].socket != socket) lmp_queue[kept++] = lmp_queue[i];
    lmp_queued = kept;
    lmp_real_socket_destroy(socket);
}

// Sends every delayed datagram that is due; returns the microseconds until the next one, or -1.
long long lmp_impair_pump(void) {
    if (!lmp_queued && !inbox_count) return -1;
    uint64_t now = lmp_now_us();
    long long next = -1;
    for (int i = 0; i < inbox_count; i++) {
        if (!inboxes[i].first) continue;
        uint64_t due = inboxes[i].first->packet.due_us;
        long long left = due > now ? (long long)(due - now) : 0;
        if (next < 0 || left < next) next = left;
    }
    int kept = 0;
    for (int i = 0; i < lmp_queued; i++) {
        LmpDelayed *d = &lmp_queue[i];
        if (d->due_us <= now) {
            ENetBuffer buffer = { .data = d->bytes, .dataLength = d->length };
            (void)lmp_real_socket_send(d->socket, &d->address, &buffer, 1);
            continue;
        }
        long long left = (long long)(d->due_us - now);
        if (next < 0 || left < next) next = left;
        if (kept != i) lmp_queue[kept] = *d;
        kept++;
    }
    lmp_queued = kept;
    return next;
}

int enet_socket_send(ENetSocket socket, const ENetAddress *address, const ENetBuffer *buffers, size_t bufferCount) {
    if (!lmp_active || !address) return lmp_real_socket_send(socket, address, buffers, bufferCount);
    LmpImpairRule *rule = lmp_rule(socket, address->port);
    if (!rule) return lmp_real_socket_send(socket, address, buffers, bufferCount);
    size_t length = 0;
    for (size_t i = 0; i < bufferCount; i++) length += buffers[i].dataLength;
    if (rule->loss_ppm && lmp_random() % 1000000u < rule->loss_ppm) {
        lmp_dropped++;
        return (int)length;
    }
    uint64_t delay = rule->delay_us;
    if (rule->jitter_us) delay += lmp_random() % (rule->jitter_us + 1);
    if (!delay) return lmp_real_socket_send(socket, address, buffers, bufferCount);
    if (lmp_queued >= lmp_capacity || length > LMP_DATAGRAM) {
        lmp_overflow++;
        return (int)length;
    }
    LmpDelayed *d = &lmp_queue[lmp_queued++];
    d->due_us = lmp_now_us() + delay;
    d->socket = socket;
    d->address = *address;
    d->length = 0;
    for (size_t i = 0; i < bufferCount; i++) {
        memcpy(d->bytes + d->length, buffers[i].data, buffers[i].dataLength);
        d->length += buffers[i].dataLength;
    }
    lmp_delayed_count++;
    return (int)length;
}
