# ENet

Unmodified C sources, public headers and MIT license from
[lsalzman/enet v1.3.18](https://github.com/lsalzman/enet/tree/2662c0de09e36f2a2030ccc2c528a3e4c9e8138a)
(commit `2662c0de09e36f2a2030ccc2c528a3e4c9e8138a`).

The project builds these sources directly. Platform configuration and the
C3 binding live under `bindings/enet/`. The platform wrapper includes either
`unix.c` or `win32.c`, so do not add those two files to the compiler list.
