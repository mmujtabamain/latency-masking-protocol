#include <enet/enet.h>
#include <string.h>

// Keep ENet's platform-specific struct layouts on the C side.
ENetHost *lmp_open(const char *name, size_t length, int port, int peers,
                   int channels, int server, enet_uint32 version) {
    char hostname[256];
    ENetAddress address = { ENET_HOST_ANY, 0 };
    if (!length || length >= sizeof hostname || port < 1 || port > 65535)
        return NULL;
    memcpy(hostname, name, length);
    hostname[length] = 0;
    address.port = (enet_uint16)port;
    if (enet_address_set_host(&address, hostname) < 0) return NULL;
    ENetHost *host = enet_host_create(server ? &address : NULL, peers, channels, 0, 0);
    if (!host) return NULL;
    host->maximumPacketSize = 1200;
    host->maximumWaitingData = 65536;
    if (!server && !enet_host_connect(host, &address, channels, version)) {
        enet_host_destroy(host);
        return NULL;
    }
    return host;
}

int lmp_poll(ENetHost *host, int *slot, int *channel, enet_uint32 *data,
             unsigned char *buffer, size_t capacity, enet_uint32 timeout) {
    ENetEvent event = {0};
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

int lmp_send(ENetHost *host, int slot, int channel, const void *bytes,
             size_t length, int reliable) {
    if ((size_t)slot >= host->peerCount) return -1;
    ENetPacket *packet = enet_packet_create(bytes, length, reliable ? ENET_PACKET_FLAG_RELIABLE : 0);
    if (!packet) return -1;
    if (enet_peer_send(&host->peers[slot], (enet_uint8)channel, packet) < 0) {
        enet_packet_destroy(packet);
        return -1;
    }
    return 0;
}

void lmp_drop(ENetHost *host, int slot) {
    if ((size_t)slot < host->peerCount) enet_peer_disconnect_now(&host->peers[slot], 0);
}
