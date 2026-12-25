package com.mmujtabamain.lmpmc.capture;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoexistenceTest
{
    @Test
    void clientAndServerPipelinesHaveSeparateSinksAndOwnership() throws Exception
    {
        List<PacketSnapshot> clientSunk = new ArrayList<>();
        List<PacketSnapshot> serverSunk = new ArrayList<>();
        ServerCaptureSession clientSession = new ServerCaptureSession(
                Thread.currentThread(), 16, 32,
                "test-client-coexist", snapshot -> {
            synchronized (clientSunk)
            {
                clientSunk.add(snapshot);
            }
        }
        );
        ServerCaptureSession serverSession = new ServerCaptureSession(
                Thread.currentThread(), 16, 32,
                "test-server-coexist", snapshot -> {
            synchronized (serverSunk)
            {
                serverSunk.add(snapshot);
            }
        }
        );
        CaptureRouter router = new CaptureRouter();
        try
        {
            CaptureMiddleware client = clientSession.middleware();
            CaptureMiddleware server = serverSession.middleware();
            assertNotSame(client, server);
            router.install(CaptureSide.CLIENT, client);
            router.install(CaptureSide.SERVER, server);
            assertTrue(router.anyEnabled());
            assertTrue(router.isEnabled(CaptureSide.CLIENT));
            assertTrue(router.isEnabled(CaptureSide.SERVER));

            PlayerIdentity alice = new PlayerIdentity(21L, "uuid-alice");
            CaptureBinding clientBinding = clientSession.attach(CaptureMask.OUTBOUND, PlayerIdentity.NONE);
            CaptureBinding serverBinding = serverSession.attach(CaptureMask.BOTH, alice);
            assertTrue(clientBinding.tap().capturesOutbound());
            assertFalse(clientBinding.tap().capturesInbound());
            assertTrue(serverBinding.tap().capturesInbound());
            assertTrue(serverBinding.tap().capturesOutbound());

            assertTrue(client.capture(
                    clientBinding.tap(), new PacketSnapshot.Generic(
                            PlayerIdentity.NONE, clientBinding.connectionId(), clientBinding.tap().nextSequence(),
                            WireFlow.SERVERBOUND, "client-packet"
                    )
            ));
            assertTrue(server.capture(
                    serverBinding.tap(), new PacketSnapshot.Generic(
                            alice, serverBinding.connectionId(), serverBinding.tap().nextSequence(),
                            WireFlow.CLIENTBOUND, "server-packet"
                    )
            ));

            CaptureTestSupport.await(
                    () -> clientSession.intake().pendingCount() == 1
                          && serverSession.intake().pendingCount() == 1, "separate intake queues"
            );
            assertEquals(1, clientSession.drain(8));
            assertEquals(1, serverSession.drain(8));
            synchronized (clientSunk)
            {
                assertEquals(1, clientSunk.size());
                assertEquals("client-packet", clientSunk.get(0).packetTypeId());
                assertEquals(PlayerIdentity.NONE, clientSunk.get(0).playerIdentity());
            }
            synchronized (serverSunk)
            {
                assertEquals(1, serverSunk.size());
                assertEquals("server-packet", serverSunk.get(0).packetTypeId());
                assertEquals(alice, serverSunk.get(0).playerIdentity());
            }

            // Toggling one side never disables the other side's fast path.
            router.setEnabled(CaptureSide.CLIENT, false);
            assertFalse(router.isEnabled(CaptureSide.CLIENT));
            assertTrue(router.isEnabled(CaptureSide.SERVER));
            assertTrue(router.anyEnabled());
            assertFalse(client.capture(
                    clientBinding.tap(), new PacketSnapshot.Generic(
                            PlayerIdentity.NONE, clientBinding.connectionId(), clientBinding.tap().nextSequence(),
                            WireFlow.SERVERBOUND, "client-disabled"
                    )
            ));
            assertTrue(server.capture(
                    serverBinding.tap(), new PacketSnapshot.Generic(
                            alice, serverBinding.connectionId(), serverBinding.tap().nextSequence(),
                            WireFlow.SERVERBOUND, "server-still-on"
                    )
            ));
            CaptureTestSupport.await(
                    () -> serverSession.intake().pendingCount() == 1,
                    "server still captures"
            );
            assertEquals(1, serverSession.drain(8));
            assertEquals(1, clientSunk.size());

            router.setEnabled(CaptureSide.CLIENT, true);
            router.setEnabled(CaptureSide.SERVER, false);
            assertTrue(router.isEnabled(CaptureSide.CLIENT));
            assertFalse(router.isEnabled(CaptureSide.SERVER));
            assertTrue(client.capture(
                    clientBinding.tap(), new PacketSnapshot.Generic(
                            PlayerIdentity.NONE, clientBinding.connectionId(), clientBinding.tap().nextSequence(),
                            WireFlow.SERVERBOUND, "client-back-on"
                    )
            ));
            assertFalse(server.capture(
                    serverBinding.tap(), new PacketSnapshot.Generic(
                            alice, serverBinding.connectionId(), serverBinding.tap().nextSequence(),
                            WireFlow.SERVERBOUND, "server-off"
                    )
            ));
            CaptureTestSupport.await(
                    () -> clientSession.intake().pendingCount() == 1,
                    "client back on"
            );
            assertEquals(1, clientSession.drain(8));

            // Detaching/closing the client side leaves the server binding and worker intact.
            assertTrue(clientSession.detach(clientBinding));
            assertTrue(clientBinding.tap().isClosed());
            assertFalse(serverBinding.tap().isClosed());
            assertEquals(1, serverSession.activeConnections());
            assertEquals(0, clientSession.activeConnections());

            serverSession.close();
            assertTrue(serverBinding.tap().isClosed());
            assertEquals(0, serverSession.activeConnections());
            assertTrue(clientSession.middleware().workerThread().isAlive());

            // Uninstalling the old client middleware cannot remove a replacement or the server.
            CaptureMiddleware replacement = new CaptureMiddleware(
                    snapshot -> { }, 4,
                    "test-client-replacement", true
            );
            try
            {
                router.install(CaptureSide.CLIENT, replacement);
                assertFalse(router.uninstall(CaptureSide.CLIENT, client));
                assertSame(replacement, router.middleware(CaptureSide.CLIENT));
                assertSame(server, router.middleware(CaptureSide.SERVER));
                assertTrue(router.uninstall(CaptureSide.CLIENT, replacement));
                assertSame(server, router.middleware(CaptureSide.SERVER));
            }
            finally
            {
                replacement.close();
            }
        }
        finally
        {
            clientSession.close();
            serverSession.close();
        }
    }

    @Test
    void bindingReleaseOnlyDetachesOwningMiddleware()
    {
        CaptureMiddleware first = new CaptureMiddleware(snapshot -> { }, 4, "test-binding-first", true);
        CaptureMiddleware second = new CaptureMiddleware(snapshot -> { }, 4, "test-binding-second", true);
        try
        {
            ConnectionTap firstTap = first.attach(CaptureMask.BOTH);
            ConnectionTap secondTap = second.attach(CaptureMask.BOTH);
            CaptureBinding firstBinding = new CaptureBinding(first, firstTap, PlayerIdentity.NONE);
            CaptureBinding secondBinding = new CaptureBinding(
                    second, secondTap,
                    new PlayerIdentity(9L, "uuid-second")
            );

            firstBinding.release();
            assertTrue(firstTap.isClosed());
            assertEquals(0, first.activeConnections());
            assertFalse(secondTap.isClosed());
            assertEquals(1, second.activeConnections());
            assertTrue(second.capture(
                    secondTap, new PacketSnapshot.Generic(
                            secondBinding.playerIdentity(), secondBinding.connectionId(),
                            secondTap.nextSequence(), WireFlow.CLIENTBOUND, "still-owned"
                    )
            ));
        }
        finally
        {
            first.close();
            second.close();
        }
    }
}
