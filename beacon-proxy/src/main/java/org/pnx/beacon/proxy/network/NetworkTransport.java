package org.pnx.beacon.proxy.network;

import io.netty.channel.EventLoopGroup;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollDatagramChannel;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.kqueue.KQueue;
import io.netty.channel.kqueue.KQueueDatagramChannel;
import io.netty.channel.kqueue.KQueueIoHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.util.concurrent.DefaultThreadFactory;

/**
 * The Netty transport Beacon runs on: native epoll/kqueue when available, NIO otherwise.
 *
 * @param reusePort whether several sockets may bind the same port, which spreads players over all
 *                  network threads instead of funnelling every datagram through one
 */
public record NetworkTransport(String name, Class<? extends DatagramChannel> datagramChannel,
                               IoHandlerFactory ioHandlerFactory, boolean reusePort) {

    public static NetworkTransport select(boolean preferNative) {
        if (preferNative) {
            try {
                if (Epoll.isAvailable()) {
                    return new NetworkTransport("epoll", EpollDatagramChannel.class, EpollIoHandler.newFactory(), true);
                }
                if (KQueue.isAvailable()) {
                    return new NetworkTransport("kqueue", KQueueDatagramChannel.class, KQueueIoHandler.newFactory(), false);
                }
            } catch (Throwable ignored) {
                // Native library failed to load: NIO always works.
            }
        }
        return new NetworkTransport("nio", NioDatagramChannel.class, NioIoHandler.newFactory(), false);
    }

    public EventLoopGroup newEventLoopGroup(int threads, String threadName) {
        return new MultiThreadIoEventLoopGroup(threads, new DefaultThreadFactory(threadName, true), ioHandlerFactory);
    }
}
