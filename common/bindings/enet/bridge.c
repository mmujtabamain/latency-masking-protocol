#include <enet/enet.h>
#include <string.h>

// Keep ENet's platform-specific struct layouts on the C side.

static ENetHost *configure(ENetHost *host) {
    if (!host) return NULL;
    host->maximumPacketSize = 1200;
    host->maximumWaitingData = 65536;
    return host;
}

static int resolve(const char *name, size_t length, int port, ENetAddress *address) {
    char hostname[256];
    if (!length || length >= sizeof hostname || port < 1 || port > 65535) return -1;
    memcpy(hostname, name, length);
    hostname[length] = 0;
    address->host = ENET_HOST_ANY;
    address->port = (enet_uint16)port;
    return enet_address_set_host(address, hostname);
}

// Server: bind name:port. Client: an unbound host connected to name:port with `version`.
ENetHost *lmp_open(const char *name, size_t length, int port, int peers,
                   int channels, int server, enet_uint32 version) {
    ENetAddress address;
    if (resolve(name, length, port, &address) < 0) return NULL;
    ENetHost *host = configure(enet_host_create(server ? &address : NULL, peers, channels, 0, 0));
    if (!host) return NULL;
    if (!server && !enet_host_connect(host, &address, channels, version)) {
        enet_host_destroy(host);
        return NULL;
    }
    return host;
}

// A host bound to an ephemeral port on every interface; the port is written to *port.
ENetHost *lmp_listen(int peers, int channels, int *port) {
    ENetAddress address = { ENET_HOST_ANY, (enet_uint16)(*port > 0 && *port < 65536 ? *port : 0) };
    ENetHost *host = configure(enet_host_create(&address, peers, channels, 0, 0));
    if (!host) return NULL;
    ENetAddress bound;
    if (enet_socket_get_address(host->socket, &bound) < 0) {
        enet_host_destroy(host);
        return NULL;
    }
    *port = bound.port;
    return host;
}

// Connects an existing host to ipv4:port (host byte order) with connect data; returns the slot.
int lmp_connect(ENetHost *host, enet_uint32 ipv4, int port, int channels, enet_uint32 data) {
    ENetAddress address;
    address.host = ENET_HOST_TO_NET_32(ipv4);
    address.port = (enet_uint16)port;
    ENetPeer *peer = enet_host_connect(host, &address, channels, data);
    return peer ? (int)(peer - host->peers) : -1;
}

long long lmp_impair_pump(void);
int lmp_impair_socket(ENetSocket socket, int port, enet_uint32 delay_us, enet_uint32 jitter_us, enet_uint32 loss_ppm);

// Impairs datagrams this host sends to `port` (0: every destination without its own rule).
int lmp_impair(ENetHost *host, int port, enet_uint32 delay_us, enet_uint32 jitter_us, enet_uint32 loss_ppm) {
    return host ? lmp_impair_socket(host->socket, port, delay_us, jitter_us, loss_ppm) : -1;
}

int lmp_poll(ENetHost *host, int *slot, int *channel, enet_uint32 *data,
             unsigned char *buffer, size_t capacity, enet_uint32 timeout) {
    ENetEvent event = {0};
    long long due = lmp_impair_pump();
    if (due >= 0 && timeout > (enet_uint32)(due / 1000)) timeout = (enet_uint32)(due / 1000);
    int result = enet_host_service(host, &event, timeout);
    if (result <= 0) return result;
    *slot = (int)(event.peer - host->peers);
    *channel = event.channelID;
    *data = event.data;
    if (event.type == ENET_EVENT_TYPE_CONNECT)
        enet_peer_timeout(event.peer, 32, 3000, 5000);
    if (event.type == ENET_EVENT_TYPE_RECEIVE) {
        size_t length = event.packet->dataLength;
        if (length <= capacity && length) memcpy(buffer, event.packet->data, length);
        enet_packet_destroy(event.packet);
        *data = length <= capacity ? (enet_uint32)length : 0;
    }
    return event.type;
}

// delivery: 0 unreliable sequenced, 1 unreliable unsequenced, 2 reliable ordered.
int lmp_send(ENetHost *host, int slot, int channel, const void *bytes,
             size_t length, int delivery) {
    if (slot < 0 || (size_t)slot >= host->peerCount) return -1;
    enet_uint32 flags = delivery == 2 ? ENET_PACKET_FLAG_RELIABLE
                      : delivery == 1 ? ENET_PACKET_FLAG_UNSEQUENCED : 0;
    ENetPacket *packet = enet_packet_create(bytes, length, flags);
    if (!packet) return -1;
    if (enet_peer_send(&host->peers[slot], (enet_uint8)channel, packet) < 0) {
        enet_packet_destroy(packet);
        return -1;
    }
    return 0;
}

void lmp_drop(ENetHost *host, int slot) {
    // Data 1 tells the other side the close was deliberate, not a path failure.
    if (slot >= 0 && (size_t)slot < host->peerCount) enet_peer_disconnect_now(&host->peers[slot], 1);
}

// The remote address of a slot, in host byte order.
int lmp_peer_address(ENetHost *host, int slot, enet_uint32 *ipv4, int *port) {
    if (slot < 0 || (size_t)slot >= host->peerCount) return -1;
    ENetPeer *peer = &host->peers[slot];
    if (peer->state == ENET_PEER_STATE_DISCONNECTED) return -1;
    *ipv4 = ENET_NET_TO_HOST_32(peer->address.host);
    *port = peer->address.port;
    return 0;
}

// Smoothed round-trip time and its variance in milliseconds, as ENet measures them.
int lmp_peer_rtt(ENetHost *host, int slot, enet_uint32 *rtt, enet_uint32 *variance) {
    if (slot < 0 || (size_t)slot >= host->peerCount) return -1;
    ENetPeer *peer = &host->peers[slot];
    if (peer->state != ENET_PEER_STATE_CONNECTED) return -1;
    *rtt = peer->roundTripTime;
    *variance = peer->roundTripTimeVariance;
    return 0;
}

int lmp_peer_connected(ENetHost *host, int slot) {
    if (slot < 0 || (size_t)slot >= host->peerCount) return 0;
    return host->peers[slot].state == ENET_PEER_STATE_CONNECTED;
}

// Waits until either host's socket is readable or the timeout passes; b may be NULL.
int lmp_wait(ENetHost *a, ENetHost *b, enet_uint32 timeout) {
    long long due = lmp_impair_pump();
    if (due >= 0 && timeout > (enet_uint32)(due / 1000)) timeout = (enet_uint32)(due / 1000);
    ENetSocketSet set;
    ENET_SOCKETSET_EMPTY(set);
    ENET_SOCKETSET_ADD(set, a->socket);
    ENetSocket highest = a->socket;
    if (b) {
        ENET_SOCKETSET_ADD(set, b->socket);
        if (b->socket > highest) highest = b->socket;
    }
    return enet_socketset_select(highest, &set, NULL, timeout);
}

// Transport totals for one host (bytes and UDP datagrams, headers included), read and reset.
void lmp_host_traffic(ENetHost *host, enet_uint32 *sent, enet_uint32 *received,
                      enet_uint32 *packets_sent, enet_uint32 *packets_received) {
    *sent = host->totalSentData;
    *received = host->totalReceivedData;
    *packets_sent = host->totalSentPackets;
    *packets_received = host->totalReceivedPackets;
    host->totalSentData = host->totalReceivedData = 0;
    host->totalSentPackets = host->totalReceivedPackets = 0;
}
