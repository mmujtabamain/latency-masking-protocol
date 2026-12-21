// Configure the vendored platform backend without requiring autotools.
#ifdef _WIN32
#include "../../vendor/enet/win32.c"
#else
#define HAS_FCNTL 1
#define HAS_INET_PTON 1
#define HAS_INET_NTOP 1
#define HAS_MSGHDR_FLAGS 1
#define HAS_SOCKLEN_T 1
#define HAS_GETADDRINFO 1
#define HAS_GETNAMEINFO 1
#define HAS_POLL 1
#include "../../vendor/enet/unix.c"
#endif
